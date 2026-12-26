#pragma once

#include <QByteArray>
#include <QObject>
#include <QProcess>
#include <QQueue>
#include <QString>
#include <QTimer>
#include <QVector>
#include <functional>

// Handles local speaker verification (MFCC-based voiceprint), Superwhisper WAV
// transcription, warm `agy` stream-json execution, and persistent neural TTS.
class VoiceAgent : public QObject {
    Q_OBJECT

public:
    struct VoiceCheck {
        bool enrolled = false;
        bool matched = true;
        double score = 1.0;
        double threshold = 0.78;
    };

    struct FastDesktopCommand {
        enum Kind {
            None = 0,
            SwitchWorkspace,
            MoveWindowToWorkspace,
            OpenUrl,
            LaunchApp,
            BrowserPlay,
            SetVolume,
            AdjustVolume,
            SetBrightness,
            AdjustBrightness,
            WindowAction,
            LockScreen,
        };
        Kind kind = None;
        int workspaceId = -1;
        int intValue = 0;
        QString url;
        QString urlMatch;
        QString label;
        QString query;
    };

    explicit VoiceAgent(const QString &configDir, QObject *parent = nullptr);
    ~VoiceAgent() override;

    bool isEnrolled() const { return m_sampleCount > 0 && !m_voiceprint.isEmpty(); }
    int enrolledSamples() const { return m_sampleCount; }
    bool voiceMatchEnabled() const { return m_voiceMatchEnabled; }
    void setVoiceMatchEnabled(bool enabled);
    double matchThreshold() const { return m_threshold; }
    QString ttsVoice() const { return m_ttsVoice; }
    void setTtsVoice(const QString &voice);

    void warmUp(const QString &workDir = {});

    bool enrollSample(const QByteArray &wavBytes, QString *errorOut = nullptr);
    void clearVoiceprint();
    VoiceCheck verifyVoice(const QByteArray &wavBytes) const;

    static bool isSensitivePrompt(const QString &text);
    static int parseSpokenNumber(const QString &token);
    static int extractWorkspaceFromPrompt(const QString &text);
    static FastDesktopCommand parseFastDesktopCommand(const QString &text);
    static QVector<double> extractVoiceEmbedding(const QByteArray &wavBytes, QString *errorOut = nullptr);
    static double cosineSimilarity(const QVector<double> &a, const QVector<double> &b);

    void transcribeWav(const QByteArray &wavBytes,
                       std::function<void(bool ok, const QString &text, const QString &error)> callback);
    void runAgyPrompt(const QString &prompt,
                      const QString &workDir,
                      std::function<void(bool ok, const QString &reply, const QString &error)> callback);
    void synthesizeSpeechWav(const QString &text,
                             std::function<void(bool ok, const QByteArray &wavBytes)> callback);

signals:
    void voiceprintChanged();

private:
    struct TtsPending {
        QString id;
        QString voice;
        QString text;
        QString wavPath;
        std::function<void(bool ok, const QByteArray &wavBytes)> callback;
    };

    void loadVoiceprint();
    void saveVoiceprint() const;
    bool ensureTtsWorker();
    void dispatchNextTts();
    void synthesizeSpeechFallback(const QString &clean,
                                  std::function<void(bool ok, const QByteArray &wavBytes)> callback);
    bool ensureAgyWorker(const QString &workDir);
    void runAgyOneShot(const QString &instruction,
                       const QString &workDir,
                       std::function<void(bool ok, const QString &reply, const QString &error)> callback);

    QString m_configDir;
    QVector<double> m_voiceprint;
    int m_sampleCount = 0;
    bool m_voiceMatchEnabled = true;
    double m_threshold = 0.78;
    QString m_ttsVoice = QStringLiteral("ava");

    QProcess *m_ttsProc = nullptr;
    bool m_ttsWorkerReady = false;
    QByteArray m_ttsStdoutBuf;
    QQueue<TtsPending> m_ttsQueue;
    bool m_ttsInFlight = false;
    int m_ttsNextId = 1;

    QProcess *m_agyProc = nullptr;
    bool m_agyStarted = false;
    QByteArray m_agyPendingWrite;
    QString m_agyWorkDir;
    QByteArray m_agyStdoutBuf;
    bool m_agyBusy = false;
    QTimer *m_agyTimeout = nullptr;
    std::function<void(bool ok, const QString &reply, const QString &error)> m_agyCallback;
};

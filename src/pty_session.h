#pragma once

#include <QByteArray>
#include <QObject>
#include <QSocketNotifier>
#include <QString>
#include <QStringList>

// Interactive Linux PTY running the user's shell or a target CLI (e.g. herdr),
// streaming output via Qt's event loop without polling.
class PtySession : public QObject {
    Q_OBJECT

public:
    explicit PtySession(QString sessionId, QObject *parent = nullptr);
    ~PtySession() override;

    QString sessionId() const { return m_sessionId; }
    bool isRunning() const { return m_childPid > 0 && m_masterFd >= 0; }

    bool start(int cols = 80,
               int rows = 24,
               const QString &workingDir = QString(),
               const QString &program = QString(),
               const QStringList &arguments = QStringList());
    void writeInput(const QByteArray &data);
    void resize(int cols, int rows);
    void stop();

signals:
    void outputReady(const QString &sessionId, const QByteArray &data);
    void exited(const QString &sessionId, int exitCode);

private slots:
    void readFromPty();

private:
    void cleanupChild(bool sendSignal);

    QString m_sessionId;
    int m_masterFd = -1;
    qint64 m_childPid = -1;
    QSocketNotifier *m_notifier = nullptr;
};

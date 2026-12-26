#pragma once

#include <QDateTime>
#include <QHash>
#include <QObject>
#include <QString>
#include <functional>

// Verifies the local laptop user's password via PAM and manages short-lived
// cryptographic session tokens for privileged remote control and PTY access.
class PamAuth : public QObject {
    Q_OBJECT
    Q_PROPERTY(int activeSessionCount READ activeSessionCount NOTIFY sessionsChanged)
    Q_PROPERTY(int failedAttempts READ failedAttempts NOTIFY failedAttemptsChanged)
    Q_PROPERTY(bool lockedOut READ lockedOut NOTIFY failedAttemptsChanged)

public:
    using VerifierFn = std::function<bool(const QString &username, const QString &password, QString *error)>;

    explicit PamAuth(QObject *parent = nullptr, VerifierFn customVerifier = nullptr);

    QString username() const { return m_username; }
    int activeSessionCount() const;
    int failedAttempts() const { return m_failedAttempts; }
    bool lockedOut() const;
    int lockoutRemainingSeconds() const;

    // Verifies the password on a worker thread so PAM never stalls the GUI.
    void verifyAndCreateSession(const QString &deviceId,
                                const QString &deviceName,
                                const QString &password,
                                std::function<void(bool ok, const QString &token, const QString &error)> callback);

    bool validateToken(const QString &token);
    bool isTokenValid(const QString &token) const;
    bool validateTokenForDevice(const QString &token, const QString &deviceId);
    QString deviceForToken(const QString &token);
    Q_INVOKABLE void revokeAll();
    void revokeDevice(const QString &deviceId);

signals:
    void sessionsChanged();
    void failedAttemptsChanged();
    void authSucceeded(const QString &deviceName);
    void authFailed(const QString &deviceName, const QString &reason);

private:
    struct Session {
        QByteArray tokenUtf8;
        QString deviceId;
        QString deviceName;
        QDateTime expiresAt;
    };

    void pruneExpired();
    static bool pamVerify(const QString &username, const QString &password, QString *error);
    static QString generateToken();

    QString m_username;
    VerifierFn m_verifier;
    QHash<QString, Session> m_sessions;
    int m_failedAttempts = 0;
    int m_inFlightAttempts = 0;
    QDateTime m_lockoutUntil;
};

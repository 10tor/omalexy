#include "pam_auth.h"

#include <QMetaObject>
#include <QPointer>
#include <QRandomGenerator>
#include <QThread>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <openssl/crypto.h>
#include <pwd.h>
#include <security/pam_appl.h>
#include <unistd.h>

namespace {

constexpr int kMaxFailures = 5;
constexpr int kLockoutSeconds = 30;
constexpr int kSessionMinutes = 60;

bool constantTimeEqual(const QByteArray &a, const QByteArray &b) {
    if (a.size() != b.size())
        return false;
    return CRYPTO_memcmp(a.constData(), b.constData(), static_cast<size_t>(a.size())) == 0;
}

struct PamConvState {
    QByteArray password;
    ~PamConvState() {
        if (!password.isEmpty())
            OPENSSL_cleanse(password.data(), static_cast<size_t>(password.size()));
    }
};

int pamConversation(int numMsg, const struct pam_message **msg,
                    struct pam_response **resp, void *appdataPtr) {
    if (numMsg <= 0 || !appdataPtr)
        return PAM_CONV_ERR;
    auto *state = static_cast<PamConvState *>(appdataPtr);
    auto *responses = static_cast<struct pam_response *>(
        std::calloc(static_cast<size_t>(numMsg), sizeof(struct pam_response)));
    if (!responses)
        return PAM_BUF_ERR;

    for (int i = 0; i < numMsg; ++i) {
        if (msg[i]->msg_style == PAM_PROMPT_ECHO_OFF || msg[i]->msg_style == PAM_PROMPT_ECHO_ON) {
            responses[i].resp = strdup(state->password.constData());
            if (!responses[i].resp) {
                for (int j = 0; j < i; ++j) {
                    if (responses[j].resp) {
                        OPENSSL_cleanse(responses[j].resp, std::strlen(responses[j].resp));
                        std::free(responses[j].resp);
                    }
                }
                std::free(responses);
                return PAM_BUF_ERR;
            }
        } else {
            responses[i].resp = nullptr;
        }
        responses[i].resp_retcode = 0;
    }
    *resp = responses;
    return PAM_SUCCESS;
}

QString currentUsername() {
    if (const struct passwd *pw = getpwuid(geteuid()))
        return QString::fromLocal8Bit(pw->pw_name);
    return qEnvironmentVariable("USER");
}

} // namespace

PamAuth::PamAuth(QObject *parent, VerifierFn customVerifier)
    : QObject(parent), m_username(currentUsername()), m_verifier(std::move(customVerifier)) {
    if (!m_verifier)
        m_verifier = &PamAuth::pamVerify;
}

bool PamAuth::pamVerify(const QString &username, const QString &password, QString *error) {
    if (username.isEmpty() || password.isEmpty()) {
        if (error)
            *error = QStringLiteral("Password required");
        return false;
    }

    PamConvState state{password.toUtf8()};
    struct pam_conv conv{&pamConversation, &state};
    pam_handle_t *pamh = nullptr;
    const QByteArray userBytes = username.toUtf8();

    int rc = pam_start("system-auth", userBytes.constData(), &conv, &pamh);
    if (rc != PAM_SUCCESS) {
        if (error)
            *error = QString::fromLocal8Bit(pam_strerror(pamh, rc));
        if (pamh)
            pam_end(pamh, rc);
        return false;
    }

    rc = pam_authenticate(pamh, PAM_SILENT);
    if (rc == PAM_SUCCESS)
        rc = pam_acct_mgmt(pamh, PAM_SILENT);

    const bool ok = (rc == PAM_SUCCESS);
    if (!ok && error)
        *error = QString::fromLocal8Bit(pam_strerror(pamh, rc));

    pam_end(pamh, rc);
    return ok;
}

QString PamAuth::generateToken() {
    QByteArray raw(32, Qt::Uninitialized);
    auto *rng = QRandomGenerator::system();
    for (int i = 0; i < raw.size(); i += 4) {
        const quint32 v = rng->generate();
        std::memcpy(raw.data() + i, &v, 4);
    }
    return QString::fromLatin1(raw.toHex());
}

void PamAuth::pruneExpired() {
    const QDateTime now = QDateTime::currentDateTimeUtc();
    bool removed = false;
    for (auto it = m_sessions.begin(); it != m_sessions.end();) {
        if (it->expiresAt <= now) {
            it = m_sessions.erase(it);
            removed = true;
        } else {
            ++it;
        }
    }
    if (removed)
        emit sessionsChanged();
}

int PamAuth::activeSessionCount() const {
    const QDateTime now = QDateTime::currentDateTimeUtc();
    int count = 0;
    for (const Session &s : m_sessions) {
        if (s.expiresAt > now)
            ++count;
    }
    return count;
}

bool PamAuth::lockedOut() const {
    return m_lockoutUntil.isValid() && QDateTime::currentDateTimeUtc() < m_lockoutUntil;
}

int PamAuth::lockoutRemainingSeconds() const {
    if (!lockedOut())
        return 0;
    return static_cast<int>(QDateTime::currentDateTimeUtc().secsTo(m_lockoutUntil) + 1);
}

void PamAuth::verifyAndCreateSession(
    const QString &deviceId,
    const QString &deviceName,
    const QString &password,
    std::function<void(bool, const QString &, const QString &)> callback) {
    if (m_lockoutUntil.isValid() && !lockedOut()) {
        m_failedAttempts = 0;
        m_lockoutUntil = QDateTime();
        emit failedAttemptsChanged();
    }
    if (lockedOut() || (m_failedAttempts + m_inFlightAttempts) >= kMaxFailures) {
        const int secs = lockedOut() ? lockoutRemainingSeconds() : kLockoutSeconds;
        const QString msg = QStringLiteral("Too many failed attempts. Try again in %1s.").arg(secs);
        emit authFailed(deviceName, msg);
        callback(false, QString(), msg);
        return;
    }

    ++m_inFlightAttempts;
    const QString user = m_username;
    const VerifierFn verifier = m_verifier;
    auto pwCopy = std::make_shared<QString>(password.constData(), password.size());
    QPointer<PamAuth> guard(this);

    auto *thread = QThread::create([guard, user, pwCopy, verifier, deviceId, deviceName, callback = std::move(callback)]() mutable {
        QString err;
        const bool ok = verifier(user, *pwCopy, &err);
        if (!pwCopy->isEmpty()) {
            OPENSSL_cleanse(pwCopy->data(), static_cast<size_t>(pwCopy->size()) * sizeof(QChar));
            pwCopy->clear();
        }
        if (!guard)
            return;

        QMetaObject::invokeMethod(guard.data(), [guard, ok, err, deviceId, deviceName, callback = std::move(callback)]() mutable {
            if (!guard)
                return;
            if (guard->m_inFlightAttempts > 0)
                --guard->m_inFlightAttempts;
            if (ok) {
                guard->m_failedAttempts = 0;
                guard->m_lockoutUntil = QDateTime();
                emit guard->failedAttemptsChanged();

                const QString token = generateToken();
                guard->m_sessions.insert(token, Session{
                    token.toUtf8(),
                    deviceId,
                    deviceName,
                    QDateTime::currentDateTimeUtc().addSecs(kSessionMinutes * 60)
                });
                emit guard->sessionsChanged();
                emit guard->authSucceeded(deviceName);
                callback(true, token, QString());
            } else {
                ++guard->m_failedAttempts;
                if (guard->m_failedAttempts >= kMaxFailures) {
                    guard->m_lockoutUntil = QDateTime::currentDateTimeUtc().addSecs(kLockoutSeconds);
                }
                emit guard->failedAttemptsChanged();
                const QString reason = err.isEmpty() ? QStringLiteral("Incorrect laptop password") : err;
                emit guard->authFailed(deviceName, reason);
                callback(false, QString(), reason);
            }
        }, Qt::QueuedConnection);
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

bool PamAuth::isTokenValid(const QString &token) const {
    if (token.isEmpty())
        return false;
    const QByteArray target = token.toUtf8();
    const QDateTime now = QDateTime::currentDateTimeUtc();
    for (auto it = m_sessions.cbegin(); it != m_sessions.cend(); ++it) {
        if (it->expiresAt > now && constantTimeEqual(it->tokenUtf8, target))
            return true;
    }
    return false;
}

bool PamAuth::validateToken(const QString &token) {
    pruneExpired();
    if (token.isEmpty())
        return false;
    const QByteArray target = token.toUtf8();
    auto matched = m_sessions.end();
    for (auto it = m_sessions.begin(); it != m_sessions.end(); ++it) {
        if (constantTimeEqual(it->tokenUtf8, target))
            matched = it;
    }
    if (matched == m_sessions.end())
        return false;
    // Refresh sliding expiration while the phone is actively using the session.
    matched->expiresAt = QDateTime::currentDateTimeUtc().addSecs(kSessionMinutes * 60);
    return true;
}

bool PamAuth::validateTokenForDevice(const QString &token, const QString &deviceId) {
    pruneExpired();
    if (token.isEmpty() || deviceId.isEmpty())
        return false;
    const QByteArray target = token.toUtf8();
    auto matched = m_sessions.end();
    for (auto it = m_sessions.begin(); it != m_sessions.end(); ++it) {
        if (constantTimeEqual(it->tokenUtf8, target) && it->deviceId == deviceId)
            matched = it;
    }
    if (matched == m_sessions.end())
        return false;
    matched->expiresAt = QDateTime::currentDateTimeUtc().addSecs(kSessionMinutes * 60);
    return true;
}

QString PamAuth::deviceForToken(const QString &token) {
    pruneExpired();
    if (token.isEmpty())
        return {};
    const QByteArray target = token.toUtf8();
    QString found;
    for (auto it = m_sessions.cbegin(); it != m_sessions.cend(); ++it) {
        if (constantTimeEqual(it->tokenUtf8, target))
            found = it->deviceName;
    }
    return found;
}

void PamAuth::revokeAll() {
    if (m_sessions.isEmpty())
        return;
    m_sessions.clear();
    emit sessionsChanged();
}

void PamAuth::revokeDevice(const QString &deviceId) {
    bool removed = false;
    for (auto it = m_sessions.begin(); it != m_sessions.end();) {
        if (it->deviceId == deviceId) {
            it = m_sessions.erase(it);
            removed = true;
        } else {
            ++it;
        }
    }
    if (removed)
        emit sessionsChanged();
}

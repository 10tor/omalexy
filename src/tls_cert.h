#pragma once

#include <QSslCertificate>
#include <QSslKey>
#include <QString>

class TlsCert {
public:
    static TlsCert loadOrCreate(const QString &dirPath, QString *errorOut = nullptr);

    bool isValid() const { return !m_cert.isNull() && !m_key.isNull(); }
    QSslCertificate certificate() const { return m_cert; }
    QSslKey privateKey() const { return m_key; }
    QString fingerprintSha256() const { return m_fingerprint; }

private:
    QSslCertificate m_cert;
    QSslKey m_key;
    QString m_fingerprint;
};

#include "tls_cert.h"

#include <QCryptographicHash>
#include <QDir>
#include <QFile>
#include <QSaveFile>
#include <QSslSocket>
#include <memory>

#include <fcntl.h>
#include <openssl/bio.h>
#include <openssl/bn.h>
#include <openssl/evp.h>
#include <openssl/pem.h>
#include <openssl/rand.h>
#include <openssl/x509.h>
#include <openssl/x509v3.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

struct BioDeleter { void operator()(BIO *b) const { BIO_free_all(b); } };
struct EvpPkeyDeleter { void operator()(EVP_PKEY *k) const { EVP_PKEY_free(k); } };
struct X509Deleter { void operator()(X509 *x) const { X509_free(x); } };

bool writePemAtomic(const QString &path, const QByteArray &data, mode_t mode) {
    const QByteArray tmpPath = QFile::encodeName(path + QStringLiteral(".tmp.%1").arg(::getpid()));
    ::unlink(tmpPath.constData());
    const int fd = ::open(tmpPath.constData(), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, mode);
    if (fd < 0)
        return false;
    ::fchmod(fd, mode);
    const char *ptr = data.constData();
    qsizetype remaining = data.size();
    while (remaining > 0) {
        const ssize_t n = ::write(fd, ptr, static_cast<size_t>(remaining));
        if (n <= 0) {
            ::close(fd);
            ::unlink(tmpPath.constData());
            return false;
        }
        ptr += n;
        remaining -= n;
    }
    ::fsync(fd);
    ::close(fd);
    const QByteArray finalPath = QFile::encodeName(path);
    if (::rename(tmpPath.constData(), finalPath.constData()) != 0) {
        ::unlink(tmpPath.constData());
        return false;
    }
    return true;
}

bool generateSelfSigned(QByteArray *certPem, QByteArray *keyPem) {
    std::unique_ptr<EVP_PKEY, EvpPkeyDeleter> pkey(EVP_EC_gen("P-256"));
    if (!pkey)
        return false;

    std::unique_ptr<X509, X509Deleter> x509(X509_new());
    if (!x509)
        return false;

    X509_set_version(x509.get(), 2);
    unsigned char serialBytes[8]{};
    if (RAND_bytes(serialBytes, sizeof(serialBytes)) == 1) {
        serialBytes[0] &= 0x7F; // positive integer per RFC 5280
        BIGNUM *bn = BN_bin2bn(serialBytes, sizeof(serialBytes), nullptr);
        if (bn) {
            BN_to_ASN1_INTEGER(bn, X509_get_serialNumber(x509.get()));
            BN_free(bn);
        }
    } else {
        ASN1_INTEGER_set(X509_get_serialNumber(x509.get()), 1);
    }
    X509_gmtime_adj(X509_get_notBefore(x509.get()), 0);
    // Valid for 10 years so paired phones keep pinning the same identity.
    X509_gmtime_adj(X509_get_notAfter(x509.get()), 60L * 60L * 24L * 3650L);
    X509_set_pubkey(x509.get(), pkey.get());

    X509_NAME *name = X509_NAME_new();
    if (!name)
        return false;
    X509_NAME_add_entry_by_txt(name, "CN", MBSTRING_ASC,
                               reinterpret_cast<const unsigned char *>("Omalexy"), -1, -1, 0);
    X509_set_subject_name(x509.get(), name);
    X509_set_issuer_name(x509.get(), name);
    X509_NAME_free(name);

    if (X509_sign(x509.get(), pkey.get(), EVP_sha256()) <= 0)
        return false;

    std::unique_ptr<BIO, BioDeleter> certBio(BIO_new(BIO_s_mem()));
    std::unique_ptr<BIO, BioDeleter> keyBio(BIO_new(BIO_s_mem()));
    if (!certBio || !keyBio)
        return false;

    if (!PEM_write_bio_X509(certBio.get(), x509.get()))
        return false;
    if (!PEM_write_bio_PrivateKey(keyBio.get(), pkey.get(), nullptr, nullptr, 0, nullptr, nullptr))
        return false;

    BUF_MEM *certMem = nullptr;
    BUF_MEM *keyMem = nullptr;
    BIO_get_mem_ptr(certBio.get(), &certMem);
    BIO_get_mem_ptr(keyBio.get(), &keyMem);
    *certPem = QByteArray(certMem->data, static_cast<int>(certMem->length));
    *keyPem = QByteArray(keyMem->data, static_cast<int>(keyMem->length));
    return true;
}

} // namespace

TlsCert TlsCert::loadOrCreate(const QString &dirPath, QString *errorOut) {
    TlsCert result;
    QDir dir(dirPath);
    if (!dir.exists() && !dir.mkpath(".")) {
        if (errorOut)
            *errorOut = QStringLiteral("Cannot create TLS directory: ") + dirPath;
        return result;
    }

    const QString certPath = dir.filePath("cert.pem");
    const QString keyPath = dir.filePath("key.pem");

    QByteArray certBytes;
    QByteArray keyBytes;
    QFile certFile(certPath);
    QFile keyFile(keyPath);

    if (certFile.open(QIODevice::ReadOnly) && keyFile.open(QIODevice::ReadOnly)) {
        ::chmod(QFile::encodeName(keyPath).constData(), 0600);
        certBytes = certFile.readAll();
        keyBytes = keyFile.readAll();
        result.m_cert = QSslCertificate(certBytes, QSsl::Pem);
        result.m_key = QSslKey(keyBytes, QSsl::Ec, QSsl::Pem);
    }

    if (!result.isValid()) {
        if (!generateSelfSigned(&certBytes, &keyBytes)) {
            if (errorOut)
                *errorOut = QStringLiteral("OpenSSL certificate generation failed");
            return TlsCert();
        }
        if (!writePemAtomic(certPath, certBytes, 0644)
            || !writePemAtomic(keyPath, keyBytes, 0600)) {
            if (errorOut)
                *errorOut = QStringLiteral("Failed to write TLS certificate files");
            return TlsCert();
        }
        result.m_cert = QSslCertificate(certBytes, QSsl::Pem);
        result.m_key = QSslKey(keyBytes, QSsl::Ec, QSsl::Pem);
    }

    if (result.isValid())
        result.m_fingerprint = QString::fromLatin1(result.m_cert.digest(QCryptographicHash::Sha256).toHex());
    else if (errorOut)
        *errorOut = QStringLiteral("Loaded TLS certificate or key is invalid");

    return result;
}

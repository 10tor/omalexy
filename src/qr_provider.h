#pragma once

#include <QHash>
#include <QImage>
#include <QMutex>
#include <QQuickImageProvider>
#include <QString>

// Renders crisp QR codes on demand via libqrencode for pairing and APK download.
class QrProvider : public QQuickImageProvider {
public:
    QrProvider();

    void setPayload(const QString &key, const QString &payload);
    QImage requestImage(const QString &id, QSize *size, const QSize &requestedSize) override;

private:
    struct CachedQr {
        QString payload;
        int side = 0;
        QImage image;
    };

    mutable QMutex m_mutex;
    QHash<QString, QString> m_payloads;
    QHash<QString, CachedQr> m_cache;
};

#include "qr_provider.h"

#include <QImage>
#include <QMutexLocker>
#include <QPainter>
#include <QUrl>
#include <qrencode.h>

QrProvider::QrProvider() : QQuickImageProvider(QQuickImageProvider::Image) {}

void QrProvider::setPayload(const QString &key, const QString &payload) {
    QMutexLocker locker(&m_mutex);
    const bool changed = m_payloads.value(key) != payload;
    m_payloads.insert(key, payload);
    if (changed)
        m_cache.remove(key);
}

QImage QrProvider::requestImage(const QString &id, QSize *size, const QSize &requestedSize) {
    // Strip optional cache-buster query string (`pair?v=1` -> `pair`).
    const QString key = id.section('?', 0, 0);
    const int side = requestedSize.width() > 0 ? requestedSize.width() : 256;

    QString payload;
    {
        QMutexLocker locker(&m_mutex);
        payload = m_payloads.value(key);
        const auto it = m_cache.constFind(key);
        if (!payload.isEmpty() && it != m_cache.cend() && it->payload == payload && it->side == side) {
            if (size)
                *size = it->image.size();
            return it->image;
        }
    }

    if (payload.isEmpty()) {
        QImage blank(side, side, QImage::Format_ARGB32);
        blank.fill(Qt::white);
        if (size)
            *size = blank.size();
        return blank;
    }

    const QByteArray utf8 = payload.toUtf8();
    QRcode *qr = QRcode_encodeString(utf8.constData(), 0, QR_ECLEVEL_M, QR_MODE_8, 1);
    if (!qr) {
        QImage blank(side, side, QImage::Format_ARGB32);
        blank.fill(Qt::white);
        if (size)
            *size = blank.size();
        return blank;
    }

    const int margin = 4;
    const int modules = qr->width + margin * 2;
    QImage img(modules, modules, QImage::Format_ARGB32);
    img.fill(Qt::white);

    const QRgb black = qRgb(0, 0, 0);
    for (int y = 0; y < qr->width; ++y) {
        QRgb *row = reinterpret_cast<QRgb *>(img.scanLine(y + margin));
        const unsigned char *srcRow = qr->data + y * qr->width;
        for (int x = 0; x < qr->width; ++x) {
            if (srcRow[x] & 1)
                row[x + margin] = black;
        }
    }
    QRcode_free(qr);

    // Exact integer scaling keeps every QR module uniform for phone cameras.
    const int target = qMax(side, 440);
    const int scale = qMax(1, target / modules);
    QImage scaled = img.scaled(modules * scale, modules * scale,
                               Qt::KeepAspectRatio, Qt::FastTransformation);
    {
        QMutexLocker locker(&m_mutex);
        if (m_payloads.value(key) == payload)
            m_cache.insert(key, CachedQr{payload, side, scaled});
    }
    if (size)
        *size = scaled.size();
    return scaled;
}

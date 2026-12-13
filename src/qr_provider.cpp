#include "qr_provider.h"

#include <QImage>
#include <QPainter>
#include <QUrl>
#include <qrencode.h>

QrProvider::QrProvider() : QQuickImageProvider(QQuickImageProvider::Image) {}

void QrProvider::setPayload(const QString &key, const QString &payload) {
    m_payloads.insert(key, payload);
}

QImage QrProvider::requestImage(const QString &id, QSize *size, const QSize &requestedSize) {
    // Strip optional cache-buster query string (`pair?v=1` -> `pair`).
    const QString key = id.section('?', 0, 0);
    const QString payload = m_payloads.value(key);
    const int side = requestedSize.width() > 0 ? requestedSize.width() : 256;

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

    for (int y = 0; y < qr->width; ++y) {
        for (int x = 0; x < qr->width; ++x) {
            if (qr->data[y * qr->width + x] & 1)
                img.setPixelColor(x + margin, y + margin, Qt::black);
        }
    }
    QRcode_free(qr);

    // Exact integer scaling keeps every QR module uniform for phone cameras.
    const int target = qMax(side, 440);
    const int scale = qMax(1, target / modules);
    QImage scaled = img.scaled(modules * scale, modules * scale,
                               Qt::KeepAspectRatio, Qt::FastTransformation);
    if (size)
        *size = scaled.size();
    return scaled;
}

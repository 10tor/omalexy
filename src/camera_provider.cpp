#include "camera_provider.h"

CameraProvider::CameraProvider() : QQuickImageProvider(QQuickImageProvider::Image) {}

QImage CameraProvider::setFrame(const QByteArray &jpegBytes) {
    QImage img = QImage::fromData(jpegBytes, "JPEG");
    if (img.isNull())
        return {};
    QMutexLocker lock(&m_mutex);
    m_latest = img;
    return img;
}

QImage CameraProvider::requestImage(const QString &, QSize *size, const QSize &requestedSize) {
    QMutexLocker lock(&m_mutex);
    QImage img = m_latest;
    lock.unlock();

    if (img.isNull()) {
        img = QImage(320, 180, QImage::Format_ARGB32);
        img.fill(Qt::black);
    } else if (requestedSize.isValid() && !requestedSize.isEmpty()) {
        img = img.scaled(requestedSize, Qt::KeepAspectRatio, Qt::SmoothTransformation);
    }
    if (size)
        *size = img.size();
    return img;
}

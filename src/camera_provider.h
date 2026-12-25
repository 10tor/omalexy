#pragma once

#include <QImage>
#include <QMutex>
#include <QQuickImageProvider>

class CameraProvider : public QQuickImageProvider {
public:
    CameraProvider();

    QImage setFrame(const QByteArray &jpegBytes);
    QImage requestImage(const QString &id, QSize *size, const QSize &requestedSize) override;

private:
    QMutex m_mutex;
    QImage m_latest;
};

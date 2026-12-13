#pragma once

#include <QObject>
#include <QStringList>

class QWindow;

// Abstract file picker so desktop builds use xdg-desktop-portal and tests can
// inject a deterministic fake without touching the desktop portal.
class FilePicker : public QObject {
    Q_OBJECT

public:
    explicit FilePicker(QObject *parent = nullptr) : QObject(parent) {}

    virtual void openFiles(QWindow *window, const QString &title) = 0;

signals:
    void filesPicked(const QStringList &paths);
    void canceled();
    void failed(const QString &message);
};

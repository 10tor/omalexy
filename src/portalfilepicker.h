#pragma once

#include "filepicker.h"

class PortalFilePicker : public FilePicker {
    Q_OBJECT

public:
    explicit PortalFilePicker(QObject *parent = nullptr);
    void openFiles(QWindow *window, const QString &title) override;

private slots:
    void onPortalResponse(uint response, const QVariantMap &results);
};

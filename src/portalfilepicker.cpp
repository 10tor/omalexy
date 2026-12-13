#include "portalfilepicker.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusObjectPath>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>
#include <QUrl>
#include <QUuid>
#include <QVariantMap>
#include <QWindow>

namespace {
constexpr auto kPortalService = "org.freedesktop.portal.Desktop";
constexpr auto kPortalPath = "/org/freedesktop/portal/desktop";
constexpr auto kFileChooserIface = "org.freedesktop.portal.FileChooser";
constexpr auto kRequestIface = "org.freedesktop.portal.Request";
} // namespace

PortalFilePicker::PortalFilePicker(QObject *parent) : FilePicker(parent) {}

void PortalFilePicker::openFiles(QWindow *window, const QString &title) {
    const QString token = QUuid::createUuid().toString(QUuid::Id128);
    QDBusConnection bus = QDBusConnection::sessionBus();
    const QString sender = bus.baseService().mid(1).replace('.', '_');
    const QString requestPath = QStringLiteral("/org/freedesktop/portal/desktop/request/%1/%2").arg(sender, token);

    bus.connect(kPortalService, requestPath, kRequestIface, "Response",
                this, SLOT(onPortalResponse(uint,QVariantMap)));

    QVariantMap options;
    options.insert("handle_token", token);
    options.insert("multiple", true);
    options.insert("modal", true);

    const QString parentWin = window ? QStringLiteral("wayland:") : QString();
    QDBusMessage msg = QDBusMessage::createMethodCall(
        kPortalService, kPortalPath, kFileChooserIface, "OpenFile");
    msg << parentWin << title << options;

    auto *watcher = new QDBusPendingCallWatcher(bus.asyncCall(msg), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, watcher, requestPath]() {
        watcher->deleteLater();
        QDBusPendingReply<QDBusObjectPath> reply = *watcher;
        if (reply.isError()) {
            QDBusConnection::sessionBus().disconnect(
                kPortalService, requestPath, kRequestIface, "Response",
                this, SLOT(onPortalResponse(uint,QVariantMap)));
            emit failed(reply.error().message());
        }
    });
}

void PortalFilePicker::onPortalResponse(uint response, const QVariantMap &results) {
    if (response == 1 || response == 2) {
        emit canceled();
        return;
    }
    const QStringList uris = results.value("uris").toStringList();
    QStringList paths;
    for (const QString &uri : uris) {
        const QUrl url(uri);
        if (url.isLocalFile())
            paths << url.toLocalFile();
    }
    if (paths.isEmpty())
        emit canceled();
    else
        emit filesPicked(paths);
}

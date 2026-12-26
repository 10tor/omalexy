// omalexy — wireless multi-device & Omarchy companion bridge.

#include <QElapsedTimer>
#include <QFileInfo>
#include <QGuiApplication>
#include <QIcon>
#include <QJsonDocument>
#include <QJsonObject>
#include <QKeySequence>
#include <QLocalServer>
#include <QLocalSocket>
#include <QProcess>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickStyle>
#include <QQuickWindow>
#include <QStandardPaths>
#include <QThread>
#include <QTimer>
#include <QUrl>

#include <cstdio>
#include <memory>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

#include "backend.h"
#include "theme.h"
#include "translator.h"

namespace {

QString instanceServerName() {
    const QString runtimeDir = qEnvironmentVariable("XDG_RUNTIME_DIR");
    if (!runtimeDir.isEmpty()) {
        struct stat st{};
        if (::stat(QFile::encodeName(runtimeDir).constData(), &st) == 0
            && S_ISDIR(st.st_mode)
            && st.st_uid == ::geteuid()
            && (st.st_mode & 0022) == 0) {
            return runtimeDir + QStringLiteral("/omalexy-instance");
        }
    }
    return QStringLiteral("/tmp/omalexy-%1-instance").arg(::geteuid());
}

bool peerMatchesCurrentUid(QLocalSocket *conn) {
    if (!conn)
        return false;
    const qintptr fd = conn->socketDescriptor();
    if (fd < 0)
        return false;
    struct ucred cred{};
    socklen_t len = sizeof(cred);
    if (::getsockopt(static_cast<int>(fd), SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0)
        return false;
    return cred.uid == ::geteuid();
}

} // namespace

int main(int argc, char *argv[]) {
    bool daemonMode = false;
    bool printReply = false;
    int ipcTimeoutMs = 1500;
    QString ipcAction;
    for (int i = 1; i < argc; ++i) {
        if (qstrcmp(argv[i], "--daemon") == 0)
            daemonMode = true;
        else if (qstrcmp(argv[i], "--request-phone-unlock") == 0)
            ipcAction = QStringLiteral("request_phone_unlock");
        else if (qstrcmp(argv[i], "--ring-phone") == 0)
            ipcAction = QStringLiteral("ring_phone");
        else if (qstrcmp(argv[i], "--send-clipboard") == 0)
            ipcAction = QStringLiteral("send_clipboard");
        else if (qstrcmp(argv[i], "--answer-call") == 0)
            ipcAction = QStringLiteral("answer_call");
        else if (qstrcmp(argv[i], "--decline-call") == 0)
            ipcAction = QStringLiteral("decline_call");
        else if (qstrcmp(argv[i], "--end-call") == 0)
            ipcAction = QStringLiteral("end_call");
        else if (qstrcmp(argv[i], "--toggle-call-mute") == 0)
            ipcAction = QStringLiteral("toggle_call_mute");
        else if (qstrcmp(argv[i], "--call-to-phone") == 0)
            ipcAction = QStringLiteral("call_to_phone");
        else if (qstrcmp(argv[i], "--call-to-laptop") == 0)
            ipcAction = QStringLiteral("call_to_laptop");
        else if (qstrcmp(argv[i], "--dial-call") == 0 && i + 1 < argc)
            ipcAction = QStringLiteral("dial_call:") + QString::fromUtf8(argv[++i]);
        else if (qstrncmp(argv[i], "--dial-call=", 12) == 0)
            ipcAction = QStringLiteral("dial_call:") + QString::fromUtf8(argv[i] + 12);
        else if (qstrcmp(argv[i], "--status-json") == 0) {
            ipcAction = QStringLiteral("status_json");
            printReply = true;
        } else if (qstrcmp(argv[i], "--mount-phone") == 0)
            ipcAction = QStringLiteral("mount_phone");
        else if (qstrcmp(argv[i], "--unmount-phone") == 0)
            ipcAction = QStringLiteral("unmount_phone");
        else if (qstrcmp(argv[i], "--open-phone-files") == 0)
            ipcAction = QStringLiteral("open_phone_files");
        else if (qstrcmp(argv[i], "--toggle-wifi-mic") == 0)
            ipcAction = QStringLiteral("toggle_wifi_mic");
        else if (qstrcmp(argv[i], "--toggle-webcam") == 0)
            ipcAction = QStringLiteral("toggle_webcam");
        else if (qstrcmp(argv[i], "--toggle-sidecar") == 0)
            ipcAction = QStringLiteral("toggle_sidecar");
        else if (qstrcmp(argv[i], "--toggle-dnd") == 0)
            ipcAction = QStringLiteral("toggle_dnd");
        else if (qstrcmp(argv[i], "--mirror-phone") == 0)
            ipcAction = QStringLiteral("mirror_phone");
        else if (qstrcmp(argv[i], "--open-handoff") == 0)
            ipcAction = QStringLiteral("open_handoff");
        else if (qstrcmp(argv[i], "--send-file") == 0 && i + 1 < argc)
            ipcAction = QStringLiteral("send_file:") + QString::fromUtf8(argv[++i]);
        else if (qstrcmp(argv[i], "--send-url") == 0 && i + 1 < argc)
            ipcAction = QStringLiteral("send_url:") + QString::fromUtf8(argv[++i]);
        else if (qstrcmp(argv[i], "--handoff-tab") == 0 && i + 1 < argc) {
            const QString url = QString::fromUtf8(argv[++i]);
            const QString title = (i + 1 < argc && argv[i + 1][0] != '-') ? QString::fromUtf8(argv[++i]) : QString();
            const QByteArray json = QJsonDocument(QJsonObject{{"url", url}, {"title", title}})
                                        .toJson(QJsonDocument::Compact);
            ipcAction = QStringLiteral("handoff_tab:") + QString::fromUtf8(json);
        } else if (qstrcmp(argv[i], "--approve-auth") == 0) {
            const QString label = (i + 1 < argc && argv[i + 1][0] != '-') ? QString::fromUtf8(argv[++i]) : QStringLiteral("sudo");
            ipcAction = QStringLiteral("approve_auth:") + label;
            printReply = true;
            ipcTimeoutMs = 32000;
        } else if (qstrcmp(argv[i], "--open-gui") == 0)
            ipcAction = QStringLiteral("yield_or_raise");
        else if (argv[i][0] != '-' && QFileInfo::exists(QString::fromUtf8(argv[i])))
            ipcAction = QStringLiteral("send_file:") + QFileInfo(QString::fromUtf8(argv[i])).absoluteFilePath();
    }

    if (daemonMode) {
        // The daemon is a QGuiApplication (Wayland clipboard sync), but it
        // can be started before the compositor creates its socket, where Qt
        // aborts with a core dump. Wait briefly for a display socket, then
        // fail cleanly so systemd supervision retries.
        const QString waylandDisplay = qEnvironmentVariable("WAYLAND_DISPLAY");
        const QString runtimeDir = qEnvironmentVariable("XDG_RUNTIME_DIR");
        const QString x11Display = qEnvironmentVariable("DISPLAY");
        auto displayReady = [&]() {
            if (!waylandDisplay.isEmpty()) {
                const QString socketPath = QFileInfo(waylandDisplay).isAbsolute() || runtimeDir.isEmpty()
                    ? waylandDisplay
                    : runtimeDir + QLatin1Char('/') + waylandDisplay;
                if (QFileInfo::exists(socketPath))
                    return true;
            }
            if (!x11Display.isEmpty()) {
                const int colon = x11Display.indexOf(QLatin1Char(':'));
                if (colon >= 0) {
                    QString numStr = x11Display.mid(colon + 1);
                    const int dot = numStr.indexOf(QLatin1Char('.'));
                    if (dot >= 0)
                        numStr = numStr.left(dot);
                    bool ok = false;
                    const int num = numStr.toInt(&ok);
                    if (ok && QFileInfo::exists(QStringLiteral("/tmp/.X11-unix/X%1").arg(num)))
                        return true;
                }
            }
            return false;
        };
        QElapsedTimer deadline;
        deadline.start();
        while (!displayReady() && deadline.elapsed() < 30000)
            QThread::msleep(200);
        if (!displayReady()) {
            // No QGuiApplication exists yet, so qWarning may not reach stderr.
            std::fprintf(stderr, "omalexy: no display available for daemon; exiting for supervision restart\n");
            return 1;
        }
    }

    QGuiApplication app(argc, argv);
    app.setApplicationName("omalexy");
    app.setApplicationVersion("0.1.0");
    app.setDesktopFileName("omalexy");
    app.setWindowIcon(QIcon::fromTheme("omalexy", QIcon(":/omalexy.svg")));

    if (!ipcAction.isEmpty() && ipcAction != QLatin1String("yield_or_raise")) {
        QLocalSocket reqSock;
        reqSock.connectToServer(instanceServerName());
        if (reqSock.waitForConnected(400)) {
            if (!peerMatchesCurrentUid(&reqSock)) {
                reqSock.abort();
                return 1;
            }
            reqSock.write(ipcAction.toUtf8() + '\n');
            reqSock.flush();
            if (reqSock.waitForReadyRead(ipcTimeoutMs)) {
                const QByteArray reply = reqSock.readAll().trimmed();
                if (printReply && !reply.isEmpty())
                    std::fwrite(reply.constData(), 1, static_cast<size_t>(reply.size()), stdout), std::fputc('\n', stdout);
                reqSock.disconnectFromServer();
                if (ipcAction.startsWith(QLatin1String("approve_auth:")))
                    return reply == "approved" ? 0 : 1;
                return 0;
            }
            reqSock.disconnectFromServer();
            return 1;
        }
        return 1;
    }

    if (daemonMode)
        app.setQuitOnLastWindowClosed(false);

    const bool lookMode = !qEnvironmentVariable("OMARCHY_LOOK_SCREENSHOT").isEmpty();

    if (!lookMode) {
        QLocalSocket probe;
        probe.connectToServer(instanceServerName());
        if (probe.waitForConnected(250)) {
            if (!peerMatchesCurrentUid(&probe)) {
                probe.abort();
                qWarning("Refusing IPC connection to peer with unexpected UID");
                return 1;
            }
            if (daemonMode) {
                // GUI or daemon already active; keep existing instance running.
                probe.disconnectFromServer();
                return 0;
            }
            // GUI requested: ask an active daemon to yield the port, or raise an active GUI.
            probe.write("yield_or_raise\n");
            probe.flush();
            if (probe.waitForReadyRead(800)) {
                const QByteArray reply = probe.readAll().trimmed();
                if (reply == "raised")
                    return 0;
            }
            probe.disconnectFromServer();
            if (const QString systemctl = QStandardPaths::findExecutable("systemctl"); !systemctl.isEmpty()) {
                QProcess stopProc;
                stopProc.start(systemctl, {"--user", "stop", "omalexy.service"});
                stopProc.waitForFinished(1500);
            }
            QThread::msleep(120);
        }
    }

    QQuickStyle::setStyle("Material");

    Translator translator;
    app.installTranslator(&translator);

    Theme theme;
    Backend backend;

    if (daemonMode && !backend.server()->isListening()) {
        // A daemon with no listening server can never pair. Exit nonzero so
        // systemd (Restart=on-failure) retries instead of keeping a zombie.
        std::fprintf(stderr, "omalexy: daemon server failed to start; exiting for supervision restart\n");
        return 1;
    }

    auto syncTheme = [&]() {
        const QVariantMap colors = theme.colors();
        backend.setThemePalette(QVariantMap{
            {"accent", theme.accent().name()},
            {"accentForeground", theme.accentForeground().name()},
            {"background", theme.background().name()},
            {"foreground", theme.foreground().name()},
            {"light", theme.light()},
            {"red", colors.value("red").value<QColor>().name()},
            {"green", colors.value("green").value<QColor>().name()},
            {"blue", colors.value("blue").value<QColor>().name()},
        });
    };
    syncTheme();
    QObject::connect(&theme, &Theme::changed, &backend, syncTheme);

    QLocalServer instanceServer;
    QQuickWindow *mainWindow = nullptr;
    QList<QLocalSocket *> ipcSubscribers;

    auto pushSnapshotToSubscribers = [&](const QByteArray &payload) {
        if (ipcSubscribers.isEmpty())
            return;
        const QByteArray line = payload + '\n';
        for (QLocalSocket *sub : std::as_const(ipcSubscribers)) {
            if (sub && sub->state() == QLocalSocket::ConnectedState) {
                sub->write(line);
                sub->flush();
            }
        }
    };
    QObject::connect(&backend, &Backend::continuityJsonChanged, &app, pushSnapshotToSubscribers);

    if (!lookMode) {
        const QString sockPath = instanceServerName();
        struct stat existingSt{};
        if (::lstat(QFile::encodeName(sockPath).constData(), &existingSt) == 0
            && existingSt.st_uid != ::geteuid()) {
            qWarning("Refusing to use IPC socket path not owned by current user: %s",
                     qPrintable(sockPath));
            return 1;
        }
        instanceServer.setSocketOptions(QLocalServer::UserAccessOption);
        QLocalServer::removeServer(sockPath);
        if (instanceServer.listen(sockPath)) {
            ::chmod(QFile::encodeName(sockPath).constData(), 0600);
            QObject::connect(&instanceServer, &QLocalServer::newConnection, &app, [&]() {
                while (QLocalSocket *conn = instanceServer.nextPendingConnection()) {
                    if (!peerMatchesCurrentUid(conn)) {
                        conn->abort();
                        conn->deleteLater();
                        continue;
                    }
                    QObject::connect(conn, &QLocalSocket::readyRead, &app, [conn, daemonMode, &mainWindow, &backend, &app, &ipcSubscribers]() {
                        const QByteArray cmd = conn->readAll().trimmed();
                        auto replyAndClose = [conn](const QByteArray &resp) {
                            conn->write(resp);
                            conn->flush();
                            conn->disconnectFromServer();
                        };
                        if (cmd == "subscribe") {
                            if (!ipcSubscribers.contains(conn))
                                ipcSubscribers.append(conn);
                            const QByteArray line = QJsonDocument(QJsonObject::fromVariantMap(backend.continuitySnapshot()))
                                                        .toJson(QJsonDocument::Compact) + '\n';
                            conn->write(line);
                            conn->flush();
                        } else if (cmd == "status_json") {
                            replyAndClose(QJsonDocument(QJsonObject::fromVariantMap(backend.continuitySnapshot()))
                                              .toJson(QJsonDocument::Compact) + '\n');
                        } else if (cmd == "request_phone_unlock") {
                            const bool ok = backend.server()->requestPhoneBiometricUnlock();
                            replyAndClose(ok ? "sent\n" : "none\n");
                        } else if (cmd.startsWith("approve_auth:")) {
                            const QString label = QString::fromUtf8(cmd.mid(13));
                            if (!backend.server()->requestPhoneBiometricUnlock(QStringLiteral("sudo"), label)) {
                                replyAndClose("denied\n");
                                return;
                            }
                            auto connGuard = QPointer<QLocalSocket>(conn);
                            auto metaConn = std::make_shared<QMetaObject::Connection>();
                            auto discConn = std::make_shared<QMetaObject::Connection>();
                            *metaConn = QObject::connect(
                                backend.server(), &NetworkServer::phoneBiometricChallengeVerified, &app,
                                [connGuard, metaConn, discConn, label](const QString &purpose, const QString &cmdText, bool ok, const QString &) {
                                    if (purpose != QLatin1String("sudo") || (!label.isEmpty() && cmdText != label))
                                        return;
                                    QObject::disconnect(*metaConn);
                                    QObject::disconnect(*discConn);
                                    if (connGuard) {
                                        connGuard->write(ok ? "approved\n" : "denied\n");
                                        connGuard->flush();
                                        connGuard->disconnectFromServer();
                                    }
                                });
                            *discConn = QObject::connect(conn, &QLocalSocket::disconnected, &app, [metaConn, discConn]() {
                                QObject::disconnect(*metaConn);
                                QObject::disconnect(*discConn);
                            });
                        } else if (cmd == "ring_phone") {
                            backend.ringPhone(true);
                            replyAndClose("ok\n");
                        } else if (cmd == "send_clipboard") {
                            backend.sendClipboardNow();
                            replyAndClose("ok\n");
                        } else if (cmd == "mount_phone") {
                            backend.mountPhoneFiles();
                            replyAndClose(backend.phoneMounted() ? "ok\n" : "err\n");
                        } else if (cmd == "unmount_phone") {
                            backend.unmountPhoneFiles();
                            replyAndClose("ok\n");
                        } else if (cmd == "open_phone_files") {
                            backend.openPhoneInFiles();
                            replyAndClose("ok\n");
                        } else if (cmd == "toggle_wifi_mic") {
                            backend.toggleWifiMic();
                            replyAndClose("ok\n");
                        } else if (cmd == "toggle_webcam") {
                            backend.toggleVirtualWebcam(QString());
                            replyAndClose("ok\n");
                        } else if (cmd == "toggle_sidecar") {
                            backend.toggleSidecar();
                            replyAndClose("ok\n");
                        } else if (cmd == "toggle_dnd") {
                            backend.toggleDndSync();
                            replyAndClose("ok\n");
                        } else if (cmd == "mirror_phone") {
                            backend.startMirror(false, true);
                            replyAndClose("ok\n");
                        } else if (cmd == "open_handoff") {
                            backend.openHandoffUrl();
                            replyAndClose("ok\n");
                        } else if (cmd.startsWith("send_file:")) {
                            backend.sendFilePaths({QString::fromUtf8(cmd.mid(10))});
                            replyAndClose("ok\n");
                        } else if (cmd.startsWith("send_url:")) {
                            backend.sendUrlToPhone(QString::fromUtf8(cmd.mid(9)));
                            replyAndClose("ok\n");
                        } else if (cmd.startsWith("handoff_tab:")) {
                            const QJsonObject ho = QJsonDocument::fromJson(cmd.mid(12)).object();
                            backend.sendLaptopTabHandoff(ho.value("url").toString(), ho.value("title").toString());
                            replyAndClose("ok\n");
                        } else if (cmd == "answer_call") {
                            backend.respondToCall(QStringLiteral("answer"));
                            replyAndClose("ok\n");
                        } else if (cmd == "decline_call") {
                            backend.respondToCall(QStringLiteral("decline"));
                            replyAndClose("ok\n");
                        } else if (cmd == "end_call") {
                            backend.respondToCall(QStringLiteral("end"));
                            replyAndClose("ok\n");
                        } else if (cmd == "toggle_call_mute") {
                            backend.respondToCall(QStringLiteral("mute"));
                            replyAndClose("ok\n");
                        } else if (cmd == "call_to_phone") {
                            backend.respondToCall(QStringLiteral("to_phone"));
                            replyAndClose("ok\n");
                        } else if (cmd == "call_to_laptop") {
                            backend.respondToCall(QStringLiteral("to_laptop"));
                            replyAndClose("ok\n");
                        } else if (cmd.startsWith("dial_call:")) {
                            backend.dialNumber(QString::fromUtf8(cmd.mid(10)));
                            replyAndClose("ok\n");
                        } else if (cmd == "yield_or_raise") {
                            if (daemonMode) {
                                replyAndClose("yielding\n");
                                backend.server()->stop();
                                app.quit();
                            } else {
                                if (mainWindow) {
                                    mainWindow->show();
                                    mainWindow->raise();
                                    mainWindow->requestActivate();
                                }
                                replyAndClose("raised\n");
                            }
                        }
                    });
                    QObject::connect(conn, &QLocalSocket::disconnected, conn, [conn, &ipcSubscribers]() {
                        ipcSubscribers.removeAll(conn);
                        conn->deleteLater();
                    });
                }
            });
        }
    }

    QQmlApplicationEngine engine;
    if (!daemonMode) {
        engine.addImageProvider("qr", backend.createQrProvider());
        engine.addImageProvider("camera", backend.createCameraProvider());
        engine.addImageProvider("watchscreen", backend.createWatchScreenProvider());
        QObject::connect(&translator, &Translator::changed, &engine, &QQmlEngine::retranslate);
        engine.rootContext()->setContextProperty("translator", &translator);
        engine.rootContext()->setContextProperty("theme", &theme);
        engine.rootContext()->setContextProperty("backend", &backend);
        engine.load(QUrl("qrc:/Main.qml"));
        if (engine.rootObjects().isEmpty())
            return 1;

        if (auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().constFirst())) {
            mainWindow = window;
            backend.setWindow(window);
        }

        if (!lookMode) {
            QObject::connect(&app, &QCoreApplication::aboutToQuit, &app, [&]() {
                instanceServer.close();
                backend.server()->stop();
                if (backend.backgroundServiceEnabled()) {
                    if (const QString systemctl = QStandardPaths::findExecutable("systemctl"); !systemctl.isEmpty())
                        QProcess::startDetached(systemctl, {"--user", "start", "omalexy.service"});
                }
            });
        }
    }

    if (lookMode) {
        const QString shot = qEnvironmentVariable("OMARCHY_LOOK_SCREENSHOT");
        const QStringList size = qEnvironmentVariable("OMARCHY_LOOK_SIZE").split('x');
        if (auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().constFirst()); window && size.size() == 2)
            window->resize(size[0].toInt(), size[1].toInt());
        const QStringList keys = qEnvironmentVariable("OMARCHY_LOOK_KEYS").split(' ', Qt::SkipEmptyParts);
        for (int i = 0; i < keys.size(); ++i) {
            QTimer::singleShot(800 + i * 300, &app, [&engine, key = QKeySequence(keys[i])] {
                for (QObject *shortcut : engine.rootObjects().constFirst()->findChildren<QObject *>()) {
                    if (qstrcmp(shortcut->metaObject()->className(), "QQuickShortcut") == 0
                        && shortcut->property("enabled").toBool()
                        && QKeySequence(shortcut->property("sequence").toString()) == key) {
                        QMetaObject::invokeMethod(shortcut, "activated");
                        break;
                    }
                }
            });
        }
        const int delay = qEnvironmentVariableIsSet("OMARCHY_LOOK_DELAY_MS") ? qEnvironmentVariableIntValue("OMARCHY_LOOK_DELAY_MS") : 1500;
        QTimer::singleShot(800 + keys.size() * 300 + delay, &app, [&engine, shot] {
            if (auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().constFirst()))
                window->grabWindow().save(shot);
            QCoreApplication::quit();
        });
    }

    return app.exec();
}

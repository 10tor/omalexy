// omarlexy — wireless multi-device & Omarchy companion bridge.

#include <QGuiApplication>
#include <QIcon>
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

#include "backend.h"
#include "theme.h"
#include "translator.h"

namespace {

QString instanceServerName() {
    return QStringLiteral("omarlexy-instance");
}

} // namespace

int main(int argc, char *argv[]) {
    bool daemonMode = false;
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
        else if (qstrcmp(argv[i], "--open-gui") == 0)
            ipcAction = QStringLiteral("yield_or_raise");
    }

    QGuiApplication app(argc, argv);
    app.setApplicationName("omarlexy");
    app.setApplicationVersion("0.1.0");
    app.setDesktopFileName("omarlexy");
    app.setWindowIcon(QIcon::fromTheme("omarlexy", QIcon(":/omarlexy.svg")));

    if (!ipcAction.isEmpty() && ipcAction != QLatin1String("yield_or_raise")) {
        QLocalSocket reqSock;
        reqSock.connectToServer(instanceServerName());
        if (reqSock.waitForConnected(400)) {
            reqSock.write(ipcAction.toUtf8() + '\n');
            reqSock.flush();
            reqSock.waitForReadyRead(600);
            reqSock.disconnectFromServer();
            return 0;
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
                stopProc.start(systemctl, {"--user", "stop", "omarlexy.service"});
                stopProc.waitForFinished(1500);
            }
            QThread::msleep(120);
        } else if (!daemonMode) {
            if (const QString systemctl = QStandardPaths::findExecutable("systemctl"); !systemctl.isEmpty()) {
                QProcess stopProc;
                stopProc.start(systemctl, {"--user", "stop", "omarlexy.service"});
                stopProc.waitForFinished(1000);
            }
        }
    }

    QQuickStyle::setStyle("Material");

    Translator translator;
    app.installTranslator(&translator);

    Theme theme;
    Backend backend;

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

    if (!lookMode) {
        QLocalServer::removeServer(instanceServerName());
        if (instanceServer.listen(instanceServerName())) {
            QObject::connect(&instanceServer, &QLocalServer::newConnection, &app, [&]() {
                while (QLocalSocket *conn = instanceServer.nextPendingConnection()) {
                    QObject::connect(conn, &QLocalSocket::readyRead, &app, [conn, daemonMode, &mainWindow, &backend, &app]() {
                        const QByteArray cmd = conn->readAll().trimmed();
                        if (cmd == "request_phone_unlock") {
                            const bool ok = backend.server()->requestPhoneBiometricUnlock();
                            conn->write(ok ? "sent\n" : "none\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "ring_phone") {
                            backend.ringPhone(true);
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "send_clipboard") {
                            backend.sendClipboardNow();
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "answer_call") {
                            backend.respondToCall(QStringLiteral("answer"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "decline_call") {
                            backend.respondToCall(QStringLiteral("decline"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "end_call") {
                            backend.respondToCall(QStringLiteral("end"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "toggle_call_mute") {
                            backend.respondToCall(QStringLiteral("mute"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "call_to_phone") {
                            backend.respondToCall(QStringLiteral("to_phone"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "call_to_laptop") {
                            backend.respondToCall(QStringLiteral("to_laptop"));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd.startsWith("dial_call:")) {
                            backend.dialNumber(QString::fromUtf8(cmd.mid(10)));
                            conn->write("ok\n");
                            conn->flush();
                            conn->disconnectFromServer();
                        } else if (cmd == "yield_or_raise") {
                            if (daemonMode) {
                                conn->write("yielding\n");
                                conn->flush();
                                conn->disconnectFromServer();
                                backend.server()->stop();
                                app.quit();
                            } else {
                                if (mainWindow) {
                                    mainWindow->show();
                                    mainWindow->raise();
                                    mainWindow->requestActivate();
                                }
                                conn->write("raised\n");
                                conn->flush();
                                conn->disconnectFromServer();
                            }
                        }
                    });
                    QObject::connect(conn, &QLocalSocket::disconnected, conn, &QObject::deleteLater);
                }
            });
        }
    }

    QQmlApplicationEngine engine;
    if (!daemonMode) {
        engine.addImageProvider("qr", backend.createQrProvider());
        engine.addImageProvider("camera", backend.createCameraProvider());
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
                        QProcess::startDetached(systemctl, {"--user", "start", "omarlexy.service"});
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

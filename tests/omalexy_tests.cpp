#include <QClipboard>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLocalServer>
#include <QLocalSocket>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickItem>
#include <QQuickStyle>
#include <QQuickWindow>
#include <QRegularExpression>
#include <QSslSocket>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QtEndian>
#include <QtTest>
#include <arpa/inet.h>
#include <chrono>
#include <cmath>
#include <cstring>
#include <netinet/in.h>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>

#include "backend.h"
#include "filepicker.h"
#include "pam_auth.h"
#include "phone_fuse.h"
#include "pty_session.h"
#include "theme.h"
#include "tls_cert.h"
#include "translator.h"
#include "voice_agent.h"

namespace {

bool write(const QString &path, const QByteArray &contents) {
    QFile file(path);
    return file.open(QIODevice::WriteOnly) && file.write(contents) == contents.size();
}

int lines(const QString &path) {
    QFile file(path);
    return file.open(QIODevice::ReadOnly) ? file.readAll().count('\n') : 0;
}

// The window's item with this objectName. What a Repeater, ListView or Loader
// makes isn't a QObject child of the window, so findChild never finds it; walk
// the items instead. Popups aren't items: find those with findChild.
QQuickItem *item(QQuickItem *from, const QString &name) {
    for (auto *child : from->childItems()) {
        if (child->objectName() == name)
            return child;
        if (auto *found = item(child, name))
            return found;
    }
    return nullptr;
}

// A hyprctl that answers with response.json beside it and counts its calls.
QString fakeHyprctl(const QString &directory) {
    const QString command = directory + "/hyprctl";
    write(command, "#!/bin/bash\necho >> '" + directory.toUtf8() + "/calls'\ncat '" + directory.toUtf8()
                       + "/response.json'\n");
    QFile::setPermissions(command, QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner);
    return command;
}

QJsonObject readCatalog(const QString &path) {
    QFile file(path);
    return file.open(QIODevice::ReadOnly) ? QJsonDocument::fromJson(file.readAll()).object() : QJsonObject();
}

// The placeholders in a text, sorted: %1 to %99, and the count (%n, %Ln).
QStringList placeholders(const QString &text) {
    static const QRegularExpression placeholder("%L?(?:[1-9][0-9]?|n)");
    QStringList found;
    for (auto it = placeholder.globalMatch(text); it.hasNext();)
        found << it.next().captured();
    found.sort();
    return found;
}

// Every text the sources hand to qsTr() or tr(), and whether a call passes it
// a count. It walks the code a token at a time, so a string never hides a
// comment or the other way round, C++'s adjacent literals join, and QML's
// single quotes count. A text that isn't a literal can't be in a catalog.
QMap<QString, bool> translatables(const QString &folder, QStringList *problems) {
    QMap<QString, bool> found;
    for (const QFileInfo &info : QDir(folder).entryInfoList({"*.qml", "*.js", "*.cpp", "*.h"}, QDir::Files)) {
        QFile file(info.filePath());
        if (!file.open(QIODevice::ReadOnly))
            continue;
        const QString code = QString::fromUtf8(file.readAll());
        qsizetype i = 0;
        auto literal = [&](QString *text) {
            const QChar quote = code[i++];
            for (; i < code.size() && code[i] != quote; ++i) {
                if (code[i] == '\\' && i + 1 < code.size()) {
                    const QChar escaped = code[++i];
                    const int digits = escaped == 'u' ? 4 : escaped == 'x' ? 2 : 0;
                    bool hex = false;
                    const ushort unit = code.mid(i + 1, digits).toUShort(&hex, 16);
                    if (digits && hex) {
                        *text += QChar(unit);
                        i += digits;
                    } else {
                        *text += escaped == 'n' ? QChar('\n') : escaped == 't' ? QChar('\t') : escaped;
                    }
                } else {
                    *text += code[i];
                }
            }
            ++i;
        };
        auto skipSpace = [&] {
            while (i < code.size() && code[i].isSpace())
                ++i;
        };
        while (i < code.size()) {
            const QChar c = code[i];
            if (code.mid(i, 2) == "//") {
                i = code.indexOf('\n', i);
                if (i < 0)
                    break;
            } else if (code.mid(i, 2) == "/*") {
                i = code.indexOf("*/", i + 2);
                if (i < 0)
                    break;
                i += 2;
            } else if (c == '"' || c == '\'') {
                QString skipped;
                literal(&skipped);
            } else if (c.isLetter() || c == '_') {
                const qsizetype start = i;
                while (i < code.size() && (code[i].isLetterOrNumber() || code[i] == '_'))
                    ++i;
                const QString word = code.mid(start, i - start);
                skipSpace();
                if ((word != "qsTr" && word != "tr") || i >= code.size() || code[i] != '(')
                    continue;
                ++i;
                skipSpace();
                if (i >= code.size() || (code[i] != '"' && code[i] != '\'')) {
                    *problems << info.fileName() + ": not a literal: " + code.mid(start, 40);
                    continue;
                }
                QString text;
                do {
                    literal(&text);
                    skipSpace();
                } while (i < code.size() && code[i] == '"');
                // The arguments after the text, to the call's closing parenthesis.
                int depth = 0, commas = 0;
                while (i < code.size()) {
                    const QChar d = code[i];
                    if (d == '"' || d == '\'') {
                        QString skipped;
                        literal(&skipped);
                        continue;
                    }
                    if (d == '(' || d == '[' || d == '{')
                        ++depth;
                    else if ((d == ')' || d == ']' || d == '}') && depth-- == 0)
                        break;
                    else if (d == ',' && depth == 0)
                        ++commas;
                    ++i;
                }
                found[text] = found.value(text) || commas >= 2;
            } else {
                ++i;
            }
        }
    }
    return found;
}

class FakePicker : public FilePicker {
public:
    using FilePicker::FilePicker;
    QStringList nextPaths;
    void openFiles(QWindow *, const QString &) override {
        if (nextPaths.isEmpty())
            emit canceled();
        else
            emit filesPicked(nextPaths);
    }
};

void sendTlsFrame(QSslSocket &sock, const QJsonObject &obj) {
    const QByteArray payload = QJsonDocument(obj).toJson(QJsonDocument::Compact);
    QByteArray frame(4 + payload.size(), Qt::Uninitialized);
    qToBigEndian<quint32>(static_cast<quint32>(payload.size()),
                          reinterpret_cast<uchar *>(frame.data()));
    std::memcpy(frame.data() + 4, payload.constData(), static_cast<size_t>(payload.size()));
    sock.write(frame);
    sock.flush();
}

QList<QJsonObject> readTlsFrames(QSslSocket &sock, QByteArray &buf) {
    buf.append(sock.readAll());
    QList<QJsonObject> out;
    while (buf.size() >= 4) {
        const quint32 len = qFromBigEndian<quint32>(reinterpret_cast<const uchar *>(buf.constData()));
        if (buf.size() < static_cast<qsizetype>(4 + len))
            break;
        const QByteArray payload = buf.mid(4, static_cast<qsizetype>(len));
        buf.remove(0, static_cast<qsizetype>(4 + len));
        out << QJsonDocument::fromJson(payload).object();
    }
    return out;
}

} // namespace

class OmalexyTests : public QObject {
    Q_OBJECT

private slots:
    void initTestCase() { QQuickStyle::setStyle("Material"); }

    void tlsCertPersistsIdentity() {
        QTemporaryDir dir;
        QString err;
        const TlsCert first = TlsCert::loadOrCreate(dir.path(), &err);
        QVERIFY2(first.isValid(), qPrintable(err));
        QCOMPARE(first.fingerprintSha256().size(), 64);

        const TlsCert second = TlsCert::loadOrCreate(dir.path(), &err);
        QVERIFY(second.isValid());
        QCOMPARE(second.fingerprintSha256(), first.fingerprintSha256());
    }

    void pamAuthTokensAndLockout() {
        PamAuth auth(nullptr, [](const QString &, const QString &pw, QString *err) {
            if (pw == QLatin1String("secret-pass"))
                return true;
            if (err)
                *err = QStringLiteral("Bad password");
            return false;
        });

        QString issuedToken;
        bool done = false;
        auth.verifyAndCreateSession("s25-1", "Galaxy S25", "secret-pass",
                                    [&](bool ok, const QString &tok, const QString &) {
                                        QVERIFY(ok);
                                        issuedToken = tok;
                                        done = true;
                                    });
        QTRY_VERIFY(done);
        QVERIFY(!issuedToken.isEmpty());
        QVERIFY(auth.validateToken(issuedToken));
        QCOMPARE(auth.activeSessionCount(), 1);

        auth.revokeAll();
        QVERIFY(!auth.validateToken(issuedToken));
        QCOMPARE(auth.activeSessionCount(), 0);

        for (int i = 0; i < 5; ++i) {
            bool failDone = false;
            auth.verifyAndCreateSession("s25-1", "Galaxy S25", "wrong",
                                        [&](bool ok, const QString &, const QString &) {
                                            QVERIFY(!ok);
                                            failDone = true;
                                        });
            QTRY_VERIFY(failDone);
        }
        QVERIFY(auth.lockedOut());
    }

    void ptySessionRunsShellCommand() {
        PtySession pty("test-pty");
        QByteArray output;
        connect(&pty, &PtySession::outputReady, this, [&](const QString &, const QByteArray &data) {
            output.append(data);
        });
        QVERIFY(pty.start(80, 24));
        pty.resize(100, 30);
        pty.writeInput("echo omalexy_pty_marker\nexit\n");
        QTRY_VERIFY_WITH_TIMEOUT(output.contains("omalexy_pty_marker"), 5000);
        pty.stop();
    }

    void networkPairAuthPtyClipboardAndFiles() {
        QTemporaryDir dir;
        FakePicker picker;
        const QString uploadSample = dir.filePath("sample.txt");
        QVERIFY(write(uploadSample, "hello from laptop"));
        picker.nextPaths = {uploadSample};

        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.discoveryPort = 0;
        opts.tlsPort = 0;
        opts.httpPort = 0;
        opts.filePicker = &picker;
        opts.authVerifier = [](const QString &, const QString &pw, QString *) {
            return pw == QLatin1String("laptop-pw");
        };

        Backend backend(opts);
        QVERIFY(backend.tlsPort() > 0);
        QVERIFY(backend.httpPort() > 0);
        const QString pairCode = backend.pairingCode();

        QSslSocket phone;
        phone.setPeerVerifyMode(QSslSocket::VerifyNone);
        connect(&phone, &QSslSocket::sslErrors, &phone, [&](const QList<QSslError> &) {
            phone.ignoreSslErrors();
        });
        phone.connectToHostEncrypted("127.0.0.1", static_cast<quint16>(backend.tlsPort()));
        QTRY_VERIFY_WITH_TIMEOUT(phone.isEncrypted(), 5000);

        QByteArray rx;
        QList<QJsonObject> msgs;
        auto pump = [&]() {
            QCoreApplication::processEvents();
            msgs.append(readTlsFrames(phone, rx));
        };

        // 1. Pair with valid code
        sendTlsFrame(phone, QJsonObject{
            {"type", "pair.request"},
            {"deviceId", "s25-id"},
            {"deviceName", "Galaxy S25"},
            {"model", "SM-S931B"},
            {"code", pairCode},
        });
        QTRY_VERIFY(([&]() { pump(); return !msgs.isEmpty(); })());
        QCOMPARE(msgs.takeFirst().value("ok").toBool(), true);
        QTRY_VERIFY(backend.phoneConnected());

        // 2. Unauthenticated privileged PTY request is denied
        sendTlsFrame(phone, QJsonObject{{"type", "pty.open"}, {"sessionId", "s1"}});
        QTRY_VERIFY(([&]() { pump(); return !msgs.isEmpty(); })());
        QCOMPARE(msgs.takeFirst().value("type").toString(), QString("auth.required"));

        // 3. Wrong laptop password fails, right password succeeds
        sendTlsFrame(phone, QJsonObject{{"type", "auth.login"}, {"password", "nope"}});
        QTRY_VERIFY(([&]() { pump(); return !msgs.isEmpty(); })());
        QCOMPARE(msgs.takeFirst().value("ok").toBool(), false);

        sendTlsFrame(phone, QJsonObject{{"type", "auth.login"}, {"password", "laptop-pw"}});
        QTRY_VERIFY(([&]() { pump(); return !msgs.isEmpty(); })());
        const QJsonObject authOk = msgs.takeFirst();
        QCOMPARE(authOk.value("ok").toBool(), true);
        const QString authToken = authOk.value("authToken").toString();
        QVERIFY(!authToken.isEmpty());

        // 4. Authenticated PTY executes command and streams output
        sendTlsFrame(phone, QJsonObject{{"type", "pty.open"}, {"sessionId", "s1"}, {"authToken", authToken}});
        sendTlsFrame(phone, QJsonObject{
            {"type", "pty.input"},
            {"sessionId", "s1"},
            {"authToken", authToken},
            {"dataBase64", QString::fromLatin1(QByteArray("echo tls_pty_ok\n").toBase64())},
        });
        QByteArray ptyOut;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("pty.output"))
                    ptyOut.append(QByteArray::fromBase64(m.value("dataBase64").toString().toLatin1()));
            }
            return ptyOut.contains("tls_pty_ok");
        })(), 5000);

        // 5. Clipboard & file transfer phone -> laptop
        sendTlsFrame(phone, QJsonObject{{"type", "clipboard.push"}, {"text", "copied on s25"}});
        QTRY_COMPARE(backend.latestClipboard(), QString("copied on s25"));

        const QByteArray fileBytes("from phone photo bytes");
        sendTlsFrame(phone, QJsonObject{{"type", "file.offer"}, {"id", "f1"}, {"name", "pic.jpg"}, {"size", fileBytes.size()}});
        sendTlsFrame(phone, QJsonObject{{"type", "file.chunk"}, {"id", "f1"}, {"dataBase64", QString::fromLatin1(fileBytes.toBase64())}});
        sendTlsFrame(phone, QJsonObject{{"type", "file.complete"}, {"id", "f1"}});
        QTRY_VERIFY(QFile::exists(dir.filePath("dl/pic.jpg")));

        // 6. Laptop -> phone file picker triggers file.offer over TLS
        backend.sendFilesPrompt();
        bool gotOffer = false;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                if (msgs.takeFirst().value("type").toString() == QLatin1String("file.offer"))
                    gotOffer = true;
            }
            return gotOffer;
        })(), 5000);

        // 7. Locking remote access revokes the session token
        backend.lockRemoteAccess();
        QCOMPARE(backend.activeRemoteSessions(), 0);
    }

    // A dying daemon can still hold the TLS port while the GUI starts its own
    // server during handoff. start() must retry AddressInUse briefly instead
    // of failing once and leaving a dead bridge behind.
    void serverStartRetriesUntilPortFree() {
        QTemporaryDir dir;
        const int fd = ::socket(AF_INET, SOCK_STREAM, 0);
        QVERIFY(fd >= 0);
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_ANY);
        addr.sin_port = 0;
        QVERIFY(::bind(fd, reinterpret_cast<sockaddr *>(&addr), sizeof(addr)) == 0);
        QVERIFY(::listen(fd, 1) == 0);
        socklen_t len = sizeof(addr);
        QVERIFY(::getsockname(fd, reinterpret_cast<sockaddr *>(&addr), &len) == 0);
        const quint16 port = ntohs(addr.sin_port);
        QVERIFY(port > 0);

        std::thread releaser([fd]() {
            std::this_thread::sleep_for(std::chrono::milliseconds(600));
            ::close(fd);
        });

        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.discoveryPort = 0;
        opts.tlsPort = port;
        opts.httpPort = 0;
        Backend backend(opts); // start() must retry until the port frees
        releaser.join();

        QCOMPARE(backend.tlsPort(), port);
        QVERIFY(backend.server()->isListening());
        QVERIFY(backend.httpPort() > 0);
        QTcpSocket probe;
        probe.connectToHost("127.0.0.1", backend.httpPort());
        QVERIFY(probe.waitForConnected(2000));
    }

    void httpApkStreamingAndWebCompanion() {
        QTemporaryDir dir;
        const QString fakeApk = dir.filePath("Omalexy.apk");
        const QByteArray apkData = QByteArray("PK\x03\x04") + QByteArray(128 * 1024, 'A');
        QVERIFY(write(fakeApk, apkData));

        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.apkPath = fakeApk;
        opts.discoveryPort = 0;
        opts.tlsPort = 0;
        opts.httpPort = 0;
        Backend backend(opts);
        QVERIFY(backend.apkAvailable());

        auto httpExchange = [&](const QByteArray &req) -> QByteArray {
            QTcpSocket sock;
            sock.connectToHost("127.0.0.1", static_cast<quint16>(backend.httpPort()));
            QElapsedTimer timer;
            timer.start();
            while (sock.state() != QAbstractSocket::ConnectedState && timer.elapsed() < 2000)
                QCoreApplication::processEvents(QEventLoop::AllEvents, 20);
            if (sock.state() != QAbstractSocket::ConnectedState)
                return {};
            sock.write(req);
            sock.flush();
            QByteArray resp;
            while (timer.elapsed() < 4000) {
                QCoreApplication::processEvents(QEventLoop::AllEvents, 20);
                resp.append(sock.readAll());
                if (sock.state() == QAbstractSocket::UnconnectedState && sock.bytesAvailable() == 0)
                    break;
            }
            resp.append(sock.readAll());
            return resp;
        };

        // 1. HEAD /omalexy.apk returns 200 OK with full Content-Length and no body
        const QByteArray headResp = httpExchange("HEAD /omalexy.apk HTTP/1.1\r\nHost: localhost\r\n\r\n");
        QVERIFY(headResp.startsWith("HTTP/1.1 200 OK"));
        QVERIFY(headResp.contains("Content-Length: " + QByteArray::number(apkData.size())));
        QVERIFY(headResp.contains("Accept-Ranges: bytes"));

        // 2. Range GET /omalexy.apk returns 206 Partial Content with exact slice
        const QByteArray rangeResp = httpExchange(
            "GET /omalexy.apk?v=1 HTTP/1.1\r\nHost: localhost\r\nRange: bytes=0-9\r\n\r\n");
        QVERIFY(rangeResp.startsWith("HTTP/1.1 206 Partial Content"));
        const int sep = rangeResp.indexOf("\r\n\r\n");
        QVERIFY(sep > 0);
        QCOMPARE(rangeResp.mid(sep + 4), apkData.left(10));

        // 3. Full GET /omalexy.apk streams all bytes cleanly
        const QByteArray fullResp = httpExchange("GET /omalexy.apk HTTP/1.1\r\nHost: localhost\r\n\r\n");
        const int fullSep = fullResp.indexOf("\r\n\r\n");
        QVERIFY(fullSep > 0);
        QCOMPARE(fullResp.mid(fullSep + 4), apkData);

        // 4. Cross-platform Web Companion pair + upload
        const QByteArray pairBody = QJsonDocument(QJsonObject{
            {"code", backend.pairingCode()},
            {"deviceName", "Safari iOS"},
        }).toJson(QJsonDocument::Compact);
        const QByteArray pairResp = httpExchange(
            "POST /api/pair HTTP/1.1\r\nHost: localhost\r\nContent-Length: "
            + QByteArray::number(pairBody.size()) + "\r\n\r\n" + pairBody);
        const int pSep = pairResp.indexOf("\r\n\r\n");
        QVERIFY(pSep > 0);
        const QJsonObject pairJson = QJsonDocument::fromJson(pairResp.mid(pSep + 4)).object();
        QVERIFY(pairJson.value("ok").toBool());
        const QString webTok = pairJson.value("token").toString();
        QVERIFY(!webTok.isEmpty());

        const QByteArray uploadData("hello from cross-platform browser");
        const QByteArray upResp = httpExchange(
            "POST /api/upload?name=note.txt HTTP/1.1\r\nHost: localhost\r\nX-Omalexy-Token: "
            + webTok.toUtf8() + "\r\nContent-Length: "
            + QByteArray::number(uploadData.size()) + "\r\n\r\n" + uploadData);
        QVERIFY(upResp.contains("\"ok\":true"));
        QVERIFY(QFile::exists(dir.filePath("dl/note.txt")));
    }

    void themeFallsBack() {
        QTemporaryDir dir;
        Theme theme(dir.path());
        QCOMPARE(theme.accent(), QColor("#FFD60A"));
        QCOMPARE(theme.accentForeground(), QColor("black"));
        QVERIFY(!theme.light());
        QCOMPARE(theme.radius(), 0);
    }

    void themeReadsThePalette() {
        QTemporaryDir dir;
        QVERIFY(QDir(dir.path()).mkpath("theme"));
        QVERIFY(write(dir.path() + "/theme/colors.toml", "mode = \"light\"\n"
                                                         "theme_type = \"dark\"\n"
                                                         "accent = \"#112233\"\n"
                                                         "bg = #fafafa # paper\n"
                                                         "foreground = '#202020'\n"
                                                         "color1 = \"#aa0000\"\n"));

        Theme theme(dir.path());
        QCOMPARE(theme.accent(), QColor("#112233"));
        QCOMPARE(theme.accentForeground(), QColor("white"));
        QCOMPARE(theme.background(), QColor("#fafafa"));
        QCOMPARE(theme.foreground(), QColor("#202020"));
        QCOMPARE(theme.colors().value("red").value<QColor>(), QColor("#aa0000"));
        QVERIFY(theme.light());
    }

    void themeAsksHyprlandAgainOnlyWhenItReloads() {
        // The fake Hyprland lives outside the theme directory, whose changes
        // the Theme also follows.
        QTemporaryDir dir, hypr;
        const QString command = fakeHyprctl(hypr.path());
        QVERIFY(write(hypr.filePath("response.json"), "{\"int\":4}"));
        QLocalServer events;
        QVERIFY(events.listen(hypr.filePath("events.sock")));

        // Once on start, and once more when the event socket connects.
        Theme theme(dir.path(), nullptr, command, events.fullServerName());
        QTRY_VERIFY(events.hasPendingConnections());
        QLocalSocket *hyprland = events.nextPendingConnection();
        QTRY_COMPARE(lines(hypr.filePath("calls")), 2);
        QTRY_COMPARE(theme.radius(), 4);

        QVERIFY(write(hypr.filePath("response.json"), "{\"int\":10}"));
        QTest::qWait(300);
        QCOMPARE(lines(hypr.filePath("calls")), 2);
        // Events arrive in pieces; only a whole configreloaded line counts.
        hyprland->write("activewindow>>kitty,~\nconfigrel");
        hyprland->flush();
        QTest::qWait(100);
        QCOMPARE(lines(hypr.filePath("calls")), 2);
        hyprland->write("oaded>>\n");
        QTRY_COMPARE(theme.radius(), 10);
        QCOMPARE(lines(hypr.filePath("calls")), 3);
    }

    void themeReachesHyprlandOnceItListens() {
        QTemporaryDir dir, hypr;
        const QString command = fakeHyprctl(hypr.path());
        QVERIFY(write(hypr.filePath("response.json"), "{\"int\":4}"));
        Theme theme(dir.path(), nullptr, command, hypr.filePath("events.sock"));
        QTRY_COMPARE(theme.radius(), 4);

        QVERIFY(write(hypr.filePath("response.json"), "{\"int\":8}"));
        QLocalServer events;
        QVERIFY(events.listen(hypr.filePath("events.sock")));
        QTRY_VERIFY_WITH_TIMEOUT(events.hasPendingConnections(), 5000);
        QTRY_COMPARE(theme.radius(), 8);
    }

    void translatorFallsBackToEnglish() {
        QTemporaryDir dir;
        Translator translator(dir.path() + "/language", dir.path());
        QCOMPARE(translator.language(), QString("en"));
        QVERIFY(translator.translate("Main", "Save").isNull());
    }

    void translatorFollowsTheLanguageFile() {
        QTemporaryDir dir;
        QVERIFY(write(dir.path() + "/language", "pt-BR\n"));
        QVERIFY(write(dir.path() + "/pt.json", R"({"Save": "Guardar", "Open": "Abrir"})"));
        QVERIFY(write(dir.path() + "/pt-BR.json", R"({"Save": "Salvar"})"));

        Translator translator(dir.path() + "/language", dir.path());
        QCOMPARE(translator.language(), QString("pt-BR"));
        QCOMPARE(translator.translate("Main", "Save"), QString("Salvar"));
        QCOMPARE(translator.translate("Main", "Open"), QString("Abrir"));
        QVERIFY(translator.translate("Main", "Quit").isNull());
    }

    void translatorSeesAFirstPick() {
        // Before the first pick there is no ~/.config/omarchy to watch.
        QTemporaryDir dir;
        QVERIFY(write(dir.path() + "/da.json", R"({"Save": "Gem"})"));
        Translator translator(dir.path() + "/omarchy/language", dir.path());
        QVERIFY(QDir(dir.path()).mkpath("omarchy"));
        QVERIFY(write(dir.path() + "/omarchy/language", "da\n"));
        QTRY_COMPARE(translator.translate("Main", "Save"), QString("Gem"));
    }

    void translatorPicksPluralForms() {
        QTemporaryDir dir;
        QVERIFY(write(dir.path() + "/language", "ru\n"));
        QVERIFY(write(dir.path() + "/en.json", R"({"%n clips": {"one": "%n clip", "other": "%n clips"},
                                                   "%n files": {"one": "%n file", "other": "%n files"}})"));
        QVERIFY(write(dir.path() + "/ru.json", R"({"%n clips": {"one": "%n клип", "few": "%n клипа", "many": "%n клипов", "other": "%n клипа"}})"));

        Translator translator(dir.path() + "/language", dir.path());
        QCOMPARE(translator.translate("Main", "%n clips", nullptr, 21), QString("%n клип"));
        QCOMPARE(translator.translate("Main", "%n clips", nullptr, 22), QString("%n клипа"));
        QCOMPARE(translator.translate("Main", "%n clips", nullptr, 25), QString("%n клипов"));
        // An untranslated counted string falls back to English, with English rules.
        QCOMPARE(translator.translate("Main", "%n files", nullptr, 21), QString("%n files"));
    }

    void englishCatalogListsEveryString() {
        // en.json is what translators work from: every text the sources
        // translate is in it, as itself or, when counted, as its English
        // plural forms, and nothing else is.
        const QString sources = QFileInfo(QFINDTESTDATA("../src/Main.qml")).absolutePath();
        QStringList problems;
        const QMap<QString, bool> used = translatables(sources, &problems);
        const QJsonObject english = readCatalog(sources + "/i18n/en.json");
        for (auto it = used.begin(); it != used.end(); ++it) {
            const QJsonValue value = english.value(it.key());
            if (value.isUndefined())
                problems << "missing from en.json: " + it.key();
            else if (it.value() && (value.toObject().keys() != QStringList{"one", "other"}
                                    || value.toObject().value("other").toString() != it.key()))
                problems << "counted, so needs its one and other forms: " + it.key();
            else if (!it.value() && value.toString() != it.key())
                problems << "should be itself: " + it.key();
        }
        for (const QString &key : english.keys())
            if (!used.contains(key))
                problems << "in en.json but no source translates it: " + key;
        QVERIFY2(problems.isEmpty(), qPrintable(problems.join('\n')));
    }

    void catalogsMatchTheEnglishOne() {
        // A catalog may lack a string (it shows in English meanwhile), but what
        // it has translates something in en.json, with the same placeholders,
        // and a counted string has every form its language uses.
        const QString folder = QFileInfo(QFINDTESTDATA("../src/i18n/en.json")).absolutePath();
        const QJsonObject english = readCatalog(folder + "/en.json");
        QStringList problems;
        for (const QFileInfo &file : QDir(folder).entryInfoList({"*.json"}, QDir::Files)) {
            const QString code = file.completeBaseName();
            const QJsonObject catalog = readCatalog(file.filePath());
            if (catalog.isEmpty())
                problems << code + ": not a JSON object, or empty";
            // Some languages reach a form only at a million ("many" in French).
            QSet<QString> categories{"other", Translator::pluralCategory(code, 1000000)};
            for (long long n = 0; n <= 1000; ++n)
                categories << Translator::pluralCategory(code, n);
            for (auto it = catalog.begin(); it != catalog.end(); ++it) {
                const QString where = code + ": " + it.key() + ": ";
                const QJsonValue source = english.value(it.key());
                if (source.isUndefined()) {
                    problems << where + "not in en.json";
                } else if (source.isString()) {
                    if (!it.value().isString() || it.value().toString().isEmpty())
                        problems << where + "needs a translation";
                    else if (placeholders(it.value().toString()) != placeholders(it.key()))
                        problems << where + "has other placeholders than the English";
                } else {
                    const QJsonObject forms = it.value().toObject();
                    const QStringList wanted = placeholders(source.toObject().value("other").toString());
                    for (const QString &category : categories)
                        if (forms.value(category).toString().isEmpty())
                            problems << where + "needs its " + category + " form";
                    // A form other than "other" may say its number in words.
                    for (auto form = forms.begin(); form != forms.end(); ++form) {
                        const QStringList has = placeholders(form.value().toString());
                        QStringList needed = wanted;
                        if (form.key() != "other")
                            needed.removeIf([&](const QString &p) { return p.endsWith('n') && !has.contains(p); });
                        if (has != needed)
                            problems << where + form.key() + " has other placeholders than the English";
                    }
                }
            }
        }
        QVERIFY2(problems.isEmpty(), qPrintable(problems.join('\n')));
    }

    void windowLoadsAndAnswersTheKeyboard() {
        // A temp language and theme, so the test never depends on the desktop's.
        QTemporaryDir dir;
        Translator translator(dir.path() + "/language");
        QCoreApplication::installTranslator(&translator);
        Theme theme(dir.path());
        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.startServer = false;
        Backend backend(opts);

        QQmlApplicationEngine engine;
        engine.addImageProvider("qr", backend.createQrProvider());
        engine.addImageProvider("camera", backend.createCameraProvider());
        engine.addImageProvider("watchscreen", backend.createWatchScreenProvider());
        QStringList warnings;
        connect(&engine, &QQmlEngine::warnings, this, [&](const QList<QQmlError> &errors) {
            for (const auto &error : errors)
                warnings << error.toString();
        });
        engine.rootContext()->setContextProperty("translator", &translator);
        engine.rootContext()->setContextProperty("theme", &theme);
        engine.rootContext()->setContextProperty("backend", &backend);
        engine.load(QUrl("qrc:/Main.qml"));
        QVERIFY(!engine.rootObjects().isEmpty());
        auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().first());
        QVERIFY(window);
        QVERIFY(QTest::qWaitForWindowExposed(window));
        window->requestActivate();
        QVERIFY(QTest::qWaitForWindowActive(window));

        auto *pages = item(window->contentItem(), "pages");
        QVERIFY(pages);
        QCOMPARE(pages->property("currentIndex").toInt(), 0);
        QTest::keyClick(window, Qt::Key_2);
        QCOMPARE(pages->property("currentIndex").toInt(), 1);
        QTest::keyClick(window, Qt::Key_6);
        QCOMPARE(pages->property("currentIndex").toInt(), 5);
        QTest::keyClick(window, Qt::Key_Escape);
        QCOMPARE(pages->property("currentIndex").toInt(), 0);

        auto *codeLabel = item(window->contentItem(), "pairingCodeLabel");
        QVERIFY(codeLabel);
        const QString beforeCode = codeLabel->property("text").toString();
        QTest::keyClick(window, Qt::Key_Space);
        QVERIFY(codeLabel->property("text").toString() != beforeCode);

        auto *help = window->findChild<QObject *>("help");
        QTest::keyClick(window, '?');
        QTRY_VERIFY(help->property("opened").toBool());
        // A Material popup animates out: `opened` drops at once, `visible` after.
        QTest::keyClick(window, Qt::Key_Escape);
        QTRY_VERIFY(!help->property("visible").toBool());

        QVERIFY2(warnings.isEmpty(), qPrintable(warnings.join('\n')));
        QCoreApplication::removeTranslator(&translator);
    }

    void telemetryAndCallAnswering() {
        QTemporaryDir dir;
        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.discoveryPort = 0;
        opts.tlsPort = 0;
        opts.httpPort = 0;
        Backend backend(opts);

        // 1. Telemetry returns bounded CPU %, accurate memory totals, loadavg & uptime
        const QVariantMap s1 = backend.bridge()->readSystemStats();
        QVERIFY(s1.contains("cpuPercent"));
        QVERIFY(s1.value("cpuPercent").toInt() >= 0 && s1.value("cpuPercent").toInt() <= 100);
        QVERIFY(s1.value("memTotalMb").toInt() > 0);
        QVERIFY(s1.value("memPercent").toInt() >= 0 && s1.value("memPercent").toInt() <= 100);
        QVERIFY(s1.contains("uptimeSec"));

        // Back-to-back call within <400ms must preserve valid CPU sample instead of dropping to 0
        const QVariantMap s2 = backend.bridge()->readSystemStats();
        QCOMPARE(s2.value("cpuPercent").toInt(), s1.value("cpuPercent").toInt());

        // 2. Call event + Call Answering over TLS
        QSslSocket phone;
        phone.setPeerVerifyMode(QSslSocket::VerifyNone);
        connect(&phone, &QSslSocket::sslErrors, &phone, [&](const QList<QSslError> &) {
            phone.ignoreSslErrors();
        });
        phone.connectToHostEncrypted("127.0.0.1", static_cast<quint16>(backend.tlsPort()));
        QTRY_VERIFY_WITH_TIMEOUT(phone.isEncrypted(), 5000);

        QByteArray rx;
        QList<QJsonObject> msgs;
        auto pump = [&]() {
            QCoreApplication::processEvents();
            msgs.append(readTlsFrames(phone, rx));
        };

        sendTlsFrame(phone, QJsonObject{
            {"type", "pair.request"},
            {"deviceId", "call-test-phone"},
            {"deviceName", "Test Phone"},
            {"model", "Pixel"},
            {"code", backend.pairingCode()},
        });
        QTRY_VERIFY(([&]() { pump(); return !msgs.isEmpty(); })());
        msgs.clear();
        QTRY_VERIFY(backend.phoneConnected());

        sendTlsFrame(phone, QJsonObject{
            {"type", "call.event"},
            {"state", "ringing"},
            {"displayName", "Ada Lovelace"},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString("ringing"));
        QVERIFY(backend.incomingCallText().contains("Ada Lovelace"));

        backend.respondToCall("answer");
        QString gotAction;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("call.action"))
                    gotAction = m.value("action").toString();
            }
            return gotAction == QLatin1String("answer");
        })(), 3000);

        sendTlsFrame(phone, QJsonObject{
            {"type", "call.action_result"},
            {"action", "answer"},
            {"ok", true},
            {"message", "Answered call"},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString("offhook"));
        QVERIFY(backend.incomingCallText().contains("Ada Lovelace"));

        sendTlsFrame(phone, QJsonObject{
            {"type", "call.action_result"},
            {"action", "end"},
            {"ok", true},
            {"message", "Ended call"},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString(""));
        QCOMPARE(backend.incomingCallText(), QString(""));

        // Verify call audio properties and failed call action feedback
        QVERIFY(!backend.callAudioActive());
        backend.enableLaptopCallAudio();
        sendTlsFrame(phone, QJsonObject{
            {"type", "call.event"},
            {"state", "ringing"},
            {"displayName", "Grace Hopper"},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString("ringing"));
        sendTlsFrame(phone, QJsonObject{
            {"type", "call.action_result"},
            {"action", "answer"},
            {"ok", false},
            {"message", "Grant Answer Phone Calls on phone"},
        });
        QTRY_VERIFY(backend.statusIsError());
        QVERIFY(backend.statusText().contains("Grant Answer Phone Calls"));
        QCOMPARE(backend.incomingCallState(), QString("ringing"));

        // Preserves caller name when offhook arrives without displayName
        sendTlsFrame(phone, QJsonObject{
            {"type", "call.event"},
            {"state", "offhook"},
            {"displayName", ""},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString("offhook"));
        QVERIFY(backend.incomingCallText().contains("Grace Hopper"));

        sendTlsFrame(phone, QJsonObject{
            {"type", "call.event"},
            {"state", "idle"},
        });
        QTRY_COMPARE(backend.incomingCallState(), QString(""));

        // Dialing from laptop sends call.dial over TLS and handles contacts list
        sendTlsFrame(phone, QJsonObject{
            {"type", "contacts.list_resp"},
            {"contacts", QJsonArray{QJsonObject{{"name", "Ada Lovelace"}, {"number", "+15551234"}}}},
        });
        QTRY_COMPARE(backend.phoneContacts().size(), 1);
        backend.dialNumber("+15551234");
        QString dialedNumber;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("call.dial"))
                    dialedNumber = m.value("number").toString();
            }
            return dialedNumber == QLatin1String("+15551234");
        })(), 3000);

        backend.respondToCall("to_phone");
        QString forwardedAction;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("call.action"))
                    forwardedAction = m.value("action").toString();
            }
            return forwardedAction == QLatin1String("to_phone");
        })(), 3000);

        // 3. Phone fingerprint prompt request over TLS
        QVERIFY(backend.server()->requestPhoneBiometricUnlock());
        QString gotBioType;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("auth.biometric_prompt"))
                    gotBioType = m.value("type").toString();
            }
            return gotBioType == QLatin1String("auth.biometric_prompt");
        })(), 3000);
    }

    void stopCallRingWhileChimeRunningDoesNotCrash() {
        QTemporaryDir dir;
        QVERIFY(dir.isValid());
        const QString marker = dir.filePath("ring_started");
        const QString fakePlayer = dir.filePath("fake-ring-player");
        QVERIFY(write(fakePlayer,
                      "#!/bin/bash\n"
                      "touch '" + marker.toUtf8() + "'\n"
                      "sleep 5\n"));
        QVERIFY(QFile::setPermissions(fakePlayer,
                                      QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner));

        const QByteArray prevPlayer = qgetenv("OMALEXY_CALL_RING_PLAYER");
        const auto restoreEnv = qScopeGuard([&]() {
            if (prevPlayer.isEmpty())
                qunsetenv("OMALEXY_CALL_RING_PLAYER");
            else
                qputenv("OMALEXY_CALL_RING_PLAYER", prevPlayer);
        });
        qputenv("OMALEXY_CALL_RING_PLAYER", fakePlayer.toUtf8());

        DesktopBridge bridge(dir.filePath("cfg"));
        bridge.startCallRing();
        QTRY_VERIFY_WITH_TIMEOUT(QFileInfo::exists(marker), 2000);

        // Regression: killing the active ring process synchronously emits finished()
        // inside waitForFinished(), clearing m_callRingProc before stopCallRing() returns.
        bridge.stopCallRing();
        QCoreApplication::processEvents();

        // Repeated start/stop must also stay clean.
        QFile::remove(marker);
        bridge.startCallRing();
        QTRY_VERIFY_WITH_TIMEOUT(QFileInfo::exists(marker), 2000);
        bridge.stopCallRing();
        QCoreApplication::processEvents();
    }

    void phoneFuseVfsCacheAndBookmarks() {
        QCOMPARE(PhoneFuse::mapRemotePath("/"), QString("/sdcard"));
        QCOMPARE(PhoneFuse::mapRemotePath("/DCIM/Camera/pic.jpg"), QString("/sdcard/DCIM/Camera/pic.jpg"));
        QCOMPARE(PhoneFuse::mapRemotePath("/../../etc/passwd"), QString("/sdcard/etc/passwd"));

        int rpcCalls = 0;
        QByteArray remoteFileBytes("hello phone fs");
        PhoneFuse fuse([&](const QJsonObject &req, int) -> QJsonObject {
            ++rpcCalls;
            const QString type = req.value("type").toString();
            const QString path = req.value("path").toString();
            if (type == "fs.list" && path == "/sdcard") {
                return QJsonObject{
                    {"ok", true},
                    {"entries", QJsonArray{
                        QJsonObject{{"name", "note.txt"}, {"isDir", false}, {"size", remoteFileBytes.size()}, {"mtimeMs", 1700000000000LL}},
                        QJsonObject{{"name", "DCIM"}, {"isDir", true}, {"size", 0}, {"mtimeMs", 1700000000000LL}},
                    }},
                };
            }
            if (type == "fs.read" && path == "/sdcard/note.txt") {
                const qint64 off = req.value("offset").toVariant().toLongLong();
                const qint64 len = req.value("length").toVariant().toLongLong();
                return QJsonObject{
                    {"ok", true},
                    {"dataBase64", QString::fromLatin1(remoteFileBytes.mid(static_cast<int>(off), static_cast<int>(len)).toBase64())},
                };
            }
            if (type == "fs.write" && path == "/sdcard/note.txt") {
                const QByteArray chunk = QByteArray::fromBase64(req.value("dataBase64").toString().toLatin1());
                remoteFileBytes = chunk;
                return QJsonObject{{"ok", true}, {"written", chunk.size()}};
            }
            if (type == "fs.mkdir" || type == "fs.unlink") {
                return QJsonObject{{"ok", true}};
            }
            if (type == "fs.stat" && path == "/sdcard/locked") {
                return QJsonObject{{"ok", false}, {"locked", true}, {"error", "locked"}};
            }
            return QJsonObject{{"ok", false}, {"error", "not found"}};
        });

        QVector<PhoneFuse::Entry> entries;
        QCOMPARE(fuse.vfsReadDir("/", &entries), 0);
        QCOMPARE(entries.size(), 2);
        QCOMPARE(rpcCalls, 1);

        // Child stat must be served from the dir-populated cache without another RPC.
        PhoneFuse::Entry st;
        QCOMPARE(fuse.vfsGetAttr("/note.txt", &st), 0);
        QCOMPARE(st.size, remoteFileBytes.size());
        QCOMPARE(rpcCalls, 1);

        QByteArray data;
        QCOMPARE(fuse.vfsRead("/note.txt", 0, 64, &data), 0);
        QCOMPARE(data, QByteArray("hello phone fs"));

        qint64 written = 0;
        QCOMPARE(fuse.vfsWrite("/note.txt", 0, QByteArray("updated"), false, true, &written), 0);
        QCOMPARE(written, 7);
        QCOMPARE(remoteFileBytes, QByteArray("updated"));
        QCOMPARE(fuse.vfsMkdir("/Shots"), 0);
        QCOMPARE(fuse.vfsUnlink("/note.txt"), 0);
        QCOMPARE(fuse.vfsGetAttr("/locked", &st), -EACCES);

        // Verify Folio & GTK bookmark sync preserves user bookmarks and adds/removes Phone cleanly.
        QTemporaryDir dir;
        QVERIFY(dir.isValid());
        const QString folioPath = dir.filePath("bookmarks.json");
        const QString gtkPath = dir.filePath("gtk-bookmarks");
        const QString mountPath = dir.filePath("Phone");
        QVERIFY(write(folioPath, "[{\"label\":\"Downloads\",\"uri\":\"file:///home/u/Downloads\"}]"));
        QVERIFY(write(gtkPath, "file:///home/u/Downloads Downloads\n"));

        QVERIFY(PhoneFuse::syncFilesAppBookmarks(mountPath, "Pixel 9", true, folioPath, gtkPath));
        const QJsonArray added = QJsonDocument::fromJson([&]() {
            QFile f(folioPath);
            return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
        }()).array();
        QCOMPARE(added.size(), 2);
        QCOMPARE(added[0].toObject().value("label").toString(), QString("Downloads"));
        QCOMPARE(added[1].toObject().value("label").toString(), QString("Pixel 9"));

        QVERIFY(PhoneFuse::syncFilesAppBookmarks(mountPath, "Pixel 9", false, folioPath, gtkPath));
        const QJsonArray removed = QJsonDocument::fromJson([&]() {
            QFile f(folioPath);
            return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
        }()).array();
        QCOMPARE(removed.size(), 1);
        QCOMPARE(removed[0].toObject().value("label").toString(), QString("Downloads"));
    }

    void continuityPacketsAndChallengeAuth() {
        QTemporaryDir dir;
        QVERIFY(dir.isValid());
        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.discoveryPort = 0;
        opts.tlsPort = 0;
        opts.httpPort = 0;
        opts.authVerifier = [](const QString &, const QString &pw, QString *err) {
            if (pw == "secret")
                return true;
            if (err)
                *err = "bad";
            return false;
        };

        Backend backend(opts);
        QSslSocket phone;
        phone.setPeerVerifyMode(QSslSocket::VerifyNone);
        connect(&phone, &QSslSocket::sslErrors, &phone, [&](const QList<QSslError> &) {
            phone.ignoreSslErrors();
        });
        phone.connectToHostEncrypted("127.0.0.1", static_cast<quint16>(backend.tlsPort()));
        QTRY_VERIFY_WITH_TIMEOUT(phone.isEncrypted(), 5000);

        QByteArray rx;
        QList<QJsonObject> msgs;
        auto pump = [&]() {
            QCoreApplication::processEvents();
            msgs.append(readTlsFrames(phone, rx));
        };

        sendTlsFrame(phone, QJsonObject{
            {"type", "pair.request"},
            {"deviceId", "cont-phone"},
            {"deviceName", "Pixel"},
            {"model", "Pixel 9"},
            {"code", backend.pairingCode()},
        });
        QTRY_VERIFY(([&]() { pump(); return backend.phoneConnected(); })());
        msgs.clear();

        // OTP push + Handoff URL update continuity snapshot
        sendTlsFrame(phone, QJsonObject{
            {"type", "otp.push"},
            {"code", "849201"},
            {"sender", "Bank"},
            {"app", "Messages"},
        });
        sendTlsFrame(phone, QJsonObject{
            {"type", "handoff.url"},
            {"url", "https://omarchy.org"},
            {"title", "Omarchy"},
        });
        QTRY_COMPARE(backend.continuitySnapshot().value("latestOtpCode").toString(), QString("849201"));
        QTRY_COMPARE(backend.continuitySnapshot().value("handoffUrl").toString(), QString("https://omarchy.org"));

        // Biometric challenge nonce verification (bad nonce rejected, matching nonce accepted)
        QSignalSpy bioSpy(backend.server(), &NetworkServer::phoneBiometricChallengeVerified);
        QVERIFY(backend.server()->requestPhoneBiometricUnlock("sudo", "pacman -Syu"));
        QString nonce;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("auth.biometric_prompt"))
                    nonce = m.value("nonce").toString();
            }
            return !nonce.isEmpty();
        })(), 3000);

        sendTlsFrame(phone, QJsonObject{
            {"type", "auth.challenge_resp"},
            {"nonce", "wrong-nonce"},
            {"ok", true},
            {"purpose", "sudo"},
        });
        QTRY_COMPARE(bioSpy.count(), 1);
        QCOMPARE(bioSpy.takeFirst().at(2).toBool(), false);

        sendTlsFrame(phone, QJsonObject{
            {"type", "auth.challenge_resp"},
            {"nonce", nonce},
            {"ok", true},
            {"purpose", "sudo"},
        });
        QTRY_COMPARE(bioSpy.count(), 1);
        QCOMPARE(bioSpy.takeFirst().at(2).toBool(), true);

        // Laptop tab handoff skips unsafe schemes and delivers https:// tabs
        backend.sendLaptopTabHandoff("javascript:alert(1)", "Evil");
        backend.sendLaptopTabHandoff("https://wiki.archlinux.org", "ArchWiki");
        QString gotTabUrl;
        QString gotTabTitle;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pump();
            while (!msgs.isEmpty()) {
                const QJsonObject m = msgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("handoff.laptop_tab")) {
                    gotTabUrl = m.value("url").toString();
                    gotTabTitle = m.value("title").toString();
                }
            }
            return gotTabUrl == QLatin1String("https://wiki.archlinux.org");
        })(), 3000);
        QCOMPARE(gotTabTitle, QString("ArchWiki"));
    }

    void mjpegBoundaryScannerAndPamAuthGuard() {
        const QByteArray frame1("\xFF\xD8\xAA\xBB\xFF\xD9", 6);
        const QByteArray frame2("\xFF\xD8\xCC\xDD\xEE\xFF\xD9", 7);
        const QByteArray partial("\xFF\xD8\x11\x22", 4);
        QByteArray buf = QByteArray("junk") + frame1 + frame2 + partial;
        QCOMPARE(DesktopBridge::extractLatestJpegFrame(&buf), frame2);
        QCOMPARE(buf, partial);

        // Finishing the partial frame yields it cleanly.
        buf.append(QByteArray("\x33\xFF\xD9", 3));
        QCOMPARE(DesktopBridge::extractLatestJpegFrame(&buf), QByteArray("\xFF\xD8\x11\x22\x33\xFF\xD9", 7));
        QVERIFY(buf.isEmpty());

        // Incremental scan-cursor overload matches the non-incremental path across split EOI bytes.
        QByteArray incBuf;
        qsizetype cursor = 0;
        incBuf.append(QByteArray("junk\xFF\xD8\x11\x22\xFF", 9));
        QVERIFY(DesktopBridge::extractLatestJpegFrame(&incBuf, &cursor).isEmpty());
        incBuf.append(QByteArray("\xD9\xFF\xD8\xAA", 4));
        QCOMPARE(DesktopBridge::extractLatestJpegFrame(&incBuf, &cursor), QByteArray("\xFF\xD8\x11\x22\xFF\xD9", 6));
        QCOMPARE(incBuf, QByteArray("\xFF\xD8\xAA", 3));
        incBuf.append(QByteArray("\xBB\xFF\xD9", 3));
        QCOMPARE(DesktopBridge::extractLatestJpegFrame(&incBuf, &cursor), QByteArray("\xFF\xD8\xAA\xBB\xFF\xD9", 6));
        QVERIFY(incBuf.isEmpty());
        QCOMPARE(cursor, qsizetype(0));

        // PAM auth helper fails fast when PAM_USER is missing or root.
        QProcess pam;
        QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
        env.insert("PAM_USER", "root");
        pam.setProcessEnvironment(env);
        pam.start(QStringLiteral(QT_TESTCASE_SOURCEDIR) + "/share/omalexy-pam-auth", {});
        QVERIFY(pam.waitForFinished(2000));
        QVERIFY(pam.exitCode() != 0);
    }

    void watchBridgeRelayAndRawKey() {
        QTemporaryDir dir;
        FakePicker picker;
        Backend::Options opts;
        opts.configDir = dir.filePath("cfg");
        opts.downloadDir = dir.filePath("dl");
        opts.discoveryPort = 0;
        opts.tlsPort = 0;
        opts.httpPort = 0;
        opts.filePicker = &picker;
        opts.authVerifier = [](const QString &, const QString &pw, QString *) {
            return pw == QLatin1String("laptop-pw");
        };

        Backend backend(opts);
        auto *watchProvider = backend.createWatchScreenProvider();
        QVERIFY(watchProvider != nullptr);

        auto connectEncrypted = [&](QSslSocket &sock) {
            sock.setPeerVerifyMode(QSslSocket::VerifyNone);
            connect(&sock, &QSslSocket::sslErrors, &sock, [&](const QList<QSslError> &) {
                sock.ignoreSslErrors();
            });
            sock.connectToHostEncrypted("127.0.0.1", static_cast<quint16>(backend.tlsPort()));
            QTRY_VERIFY_WITH_TIMEOUT(sock.isEncrypted(), 5000);
        };

        QSslSocket phone;
        connectEncrypted(phone);
        QByteArray phoneBuf;
        QList<QJsonObject> phoneMsgs;
        auto pumpPhone = [&]() {
            QCoreApplication::processEvents();
            phoneMsgs.append(readTlsFrames(phone, phoneBuf));
        };

        sendTlsFrame(phone, QJsonObject{
            {"type", "pair.request"},
            {"deviceId", "phone-1"},
            {"deviceName", "Phone"},
            {"model", "Pixel"},
            {"code", backend.pairingCode()},
        });
        QTRY_VERIFY_WITH_TIMEOUT((pumpPhone(), !phoneMsgs.isEmpty()), 3000);
        QCOMPARE(phoneMsgs.takeFirst().value("type").toString(), QString("pair.result"));

        sendTlsFrame(phone, QJsonObject{{"type", "auth.login"}, {"password", "laptop-pw"}});
        QTRY_VERIFY_WITH_TIMEOUT((pumpPhone(), phoneMsgs.size() >= 1), 3000);
        while (!phoneMsgs.isEmpty())
            phoneMsgs.takeFirst();

        // Connect Watch simultaneously without disconnecting Phone.
        QSslSocket watch;
        connectEncrypted(watch);
        QByteArray watchBuf;
        QList<QJsonObject> watchMsgs;
        auto pumpWatch = [&]() {
            QCoreApplication::processEvents();
            watchMsgs.append(readTlsFrames(watch, watchBuf));
        };

        sendTlsFrame(watch, QJsonObject{
            {"type", "pair.request"},
            {"role", "watch"},
            {"deviceId", "watch-1"},
            {"deviceName", "FB222 Watch"},
            {"model", "FB222"},
            {"code", backend.pairingCode()},
        });
        QTRY_VERIFY_WITH_TIMEOUT((pumpWatch(), !watchMsgs.isEmpty()), 3000);
        const QJsonObject watchPair = watchMsgs.takeFirst();
        QCOMPARE(watchPair.value("ok").toBool(), true);
        QCOMPARE(watchPair.value("role").toString(), QString("watch"));
        QVERIFY(backend.phoneConnected());
        QVERIFY(backend.watchConnected());

        // Authorize watch input from desktop backend and verify raw_key packet works without auth error.
        backend.unlockWatchInput("laptop-pw");
        QTRY_VERIFY_WITH_TIMEOUT(backend.watchInputUnlocked(), 3000);
        pumpWatch();
        while (!watchMsgs.isEmpty())
            watchMsgs.takeFirst();

        sendTlsFrame(watch, QJsonObject{{"type", "input.raw_key"}, {"evdev", 30}, {"pressed", true}});
        sendTlsFrame(watch, QJsonObject{{"type", "input.raw_key"}, {"evdev", 30}, {"pressed", false}});

        // Phone requests watch screen stream -> Laptop forwards watch.screen_stream to Watch.
        sendTlsFrame(phone, QJsonObject{{"type", "watch.screen_stream"}, {"active", true}, {"fps", 8}, {"quality", 50}});
        QJsonObject streamCmd;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pumpWatch();
            while (!watchMsgs.isEmpty()) {
                const QJsonObject m = watchMsgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("watch.screen_stream"))
                    streamCmd = m;
            }
            return streamCmd.value("active").toBool(false);
        })(), 3000);

        // Watch sends a 1x1 JPEG frame -> Phone receives relayed watch.screen_frame!
        QImage tiny(4, 4, QImage::Format_RGB32);
        tiny.fill(Qt::blue);
        QByteArray jpegBytes;
        QBuffer jbuf(&jpegBytes);
        jbuf.open(QIODevice::WriteOnly);
        tiny.save(&jbuf, "JPEG");

        sendTlsFrame(watch, QJsonObject{
            {"type", "watch.screen_frame"},
            {"jpegBase64", QString::fromLatin1(jpegBytes.toBase64())},
            {"width", 4},
            {"height", 4},
        });
        bool gotFrameOnPhone = false;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pumpPhone();
            while (!phoneMsgs.isEmpty()) {
                const QJsonObject m = phoneMsgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("watch.screen_frame"))
                    gotFrameOnPhone = !m.value("jpegBase64").toString().isEmpty();
            }
            return gotFrameOnPhone;
        })(), 3000);

        // Phone sends watch.tap -> Watch receives it.
        sendTlsFrame(phone, QJsonObject{{"type", "watch.tap"}, {"normX", 0.25}, {"normY", 0.75}});
        QJsonObject tapMsg;
        QTRY_VERIFY_WITH_TIMEOUT(([&]() {
            pumpWatch();
            while (!watchMsgs.isEmpty()) {
                const QJsonObject m = watchMsgs.takeFirst();
                if (m.value("type").toString() == QLatin1String("watch.tap"))
                    tapMsg = m;
            }
            return tapMsg.value("type").toString() == QLatin1String("watch.tap");
        })(), 3000);
        QCOMPARE(tapMsg.value("normX").toDouble(), 0.25);
        QCOMPARE(tapMsg.value("normY").toDouble(), 0.75);
    }

    void voiceAgentSpeakerVerifyAndSensitivity() {
        QTemporaryDir dir;
        VoiceAgent agent(dir.path());
        QVERIFY(!agent.isEnrolled());

        auto makeHarmonicWav = [](double f0, double amp) {
            const int sr = 16000;
            const int samples = sr; // 1.0 sec
            QByteArray pcm(samples * 2, Qt::Uninitialized);
            uchar *dst = reinterpret_cast<uchar *>(pcm.data());
            for (int i = 0; i < samples; ++i) {
                const double t = static_cast<double>(i) / sr;
                const double val = amp * (0.65 * std::sin(2.0 * M_PI * f0 * t)
                                          + 0.25 * std::sin(2.0 * M_PI * (2.0 * f0) * t)
                                          + 0.10 * std::sin(2.0 * M_PI * (3.0 * f0) * t));
                const qint16 s = static_cast<qint16>(qBound(-32767.0, val * 32767.0, 32767.0));
                qToLittleEndian<qint16>(s, dst + i * 2);
            }
            QByteArray wav(44 + pcm.size(), Qt::Uninitialized);
            std::memcpy(wav.data(), "RIFF", 4);
            qToLittleEndian<quint32>(static_cast<quint32>(36 + pcm.size()), reinterpret_cast<uchar *>(wav.data() + 4));
            std::memcpy(wav.data() + 8, "WAVEfmt ", 8);
            qToLittleEndian<quint32>(16, reinterpret_cast<uchar *>(wav.data() + 16));
            qToLittleEndian<quint16>(1, reinterpret_cast<uchar *>(wav.data() + 20));
            qToLittleEndian<quint16>(1, reinterpret_cast<uchar *>(wav.data() + 22));
            qToLittleEndian<quint32>(sr, reinterpret_cast<uchar *>(wav.data() + 24));
            qToLittleEndian<quint32>(sr * 2, reinterpret_cast<uchar *>(wav.data() + 28));
            qToLittleEndian<quint16>(2, reinterpret_cast<uchar *>(wav.data() + 32));
            qToLittleEndian<quint16>(16, reinterpret_cast<uchar *>(wav.data() + 34));
            std::memcpy(wav.data() + 36, "data", 4);
            qToLittleEndian<quint32>(static_cast<quint32>(pcm.size()), reinterpret_cast<uchar *>(wav.data() + 40));
            std::memcpy(wav.data() + 44, pcm.constData(), static_cast<size_t>(pcm.size()));
            return wav;
        };

        QString err;
        QVERIFY(agent.enrollSample(makeHarmonicWav(140.0, 0.45), &err));
        QVERIFY(agent.isEnrolled());
        QCOMPARE(agent.enrolledSamples(), 1);

        const auto sameCheck = agent.verifyVoice(makeHarmonicWav(145.0, 0.35));
        QVERIFY(sameCheck.matched);
        QVERIFY(sameCheck.score > 0.85);

        const auto otherCheck = agent.verifyVoice(makeHarmonicWav(950.0, 0.45));
        QVERIFY(!otherCheck.matched);
        QVERIFY(otherCheck.score < sameCheck.score);

        QVERIFY(VoiceAgent::isSensitivePrompt("run sudo pacman -Syu"));
        QVERIFY(VoiceAgent::isSensitivePrompt("delete all temp files and git push"));
        QVERIFY(!VoiceAgent::isSensitivePrompt("check if the omalexy tests pass"));
    }

    void fastDesktopVoiceIntentParsing() {
        QCOMPARE(VoiceAgent::extractWorkspaceFromPrompt("open Brave on sixth workspace"), 6);
        QCOMPARE(VoiceAgent::extractWorkspaceFromPrompt("switch to workspace 4"), 4);
        QCOMPARE(VoiceAgent::extractWorkspaceFromPrompt("play YouTube music on 6th tab"), -1);

        const auto ytOpen = VoiceAgent::parseFastDesktopCommand(
            "On my laptop, can you open Brave Browser on sixth workspace and open the website YouTube Music?");
        QCOMPARE(ytOpen.kind, VoiceAgent::FastDesktopCommand::OpenUrl);
        QCOMPARE(ytOpen.workspaceId, 6);
        QCOMPARE(ytOpen.url, QStringLiteral("https://music.youtube.com"));

        const auto ytPlay = VoiceAgent::parseFastDesktopCommand(
            "Open YouTube Music on workspace 6 and play Starboy");
        QCOMPARE(ytPlay.kind, VoiceAgent::FastDesktopCommand::BrowserPlay);
        QCOMPARE(ytPlay.workspaceId, 6);
        QCOMPARE(ytPlay.urlMatch, QStringLiteral("music.youtube.com"));
        QCOMPARE(ytPlay.query, QStringLiteral("Starboy"));

        const auto ytPlay2 = VoiceAgent::parseFastDesktopCommand(
            "Open the browser, play Starboy music, and play the music as well.");
        QCOMPARE(ytPlay2.kind, VoiceAgent::FastDesktopCommand::BrowserPlay);
        QCOMPARE(ytPlay2.query, QStringLiteral("Starboy music"));

        const auto ytPlay3 = VoiceAgent::parseFastDesktopCommand(
            "On Workspace 2, open YouTube Music on the Brave browser and play the music, one of the girls. I caught what you'd like me to do.");
        QCOMPARE(ytPlay3.kind, VoiceAgent::FastDesktopCommand::BrowserPlay);
        QCOMPARE(ytPlay3.workspaceId, 2);
        QCOMPARE(ytPlay3.query, QStringLiteral("one of the girls"));

        const auto resumeMusic = VoiceAgent::parseFastDesktopCommand("Can you play the music?");
        QCOMPARE(resumeMusic.kind, VoiceAgent::FastDesktopCommand::None);

        const auto gtaQuery = VoiceAgent::parseFastDesktopCommand(
            "Check current pricing of a console which I can play GTA 6 on.");
        QCOMPARE(gtaQuery.kind, VoiceAgent::FastDesktopCommand::None);

        const auto gtaQuery2 = VoiceAgent::parseFastDesktopCommand(
            "A console which I can play the GTA 6 on. What is the price of a console?");
        QCOMPARE(gtaQuery2.kind, VoiceAgent::FastDesktopCommand::None);

        const auto wsSwitch = VoiceAgent::parseFastDesktopCommand("switch to workspace nine");
        QCOMPARE(wsSwitch.kind, VoiceAgent::FastDesktopCommand::SwitchWorkspace);
        QCOMPARE(wsSwitch.workspaceId, 9);

        const auto vol = VoiceAgent::parseFastDesktopCommand("set volume to 75 percent");
        QCOMPARE(vol.kind, VoiceAgent::FastDesktopCommand::SetVolume);
        QCOMPARE(vol.intValue, 75);

        const auto codePrompt = VoiceAgent::parseFastDesktopCommand("refactor voice_agent.cpp to fix the bug");
        QCOMPARE(codePrompt.kind, VoiceAgent::FastDesktopCommand::None);
    }
};

QTEST_MAIN(OmalexyTests)
#include "omalexy_tests.moc"

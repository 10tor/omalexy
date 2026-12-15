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

#include "backend.h"
#include "filepicker.h"
#include "pam_auth.h"
#include "pty_session.h"
#include "theme.h"
#include "tls_cert.h"
#include "translator.h"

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

class OmarlexyTests : public QObject {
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
        pty.writeInput("echo omarlexy_pty_marker\nexit\n");
        QTRY_VERIFY_WITH_TIMEOUT(output.contains("omarlexy_pty_marker"), 5000);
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

    void httpApkStreamingAndWebCompanion() {
        QTemporaryDir dir;
        const QString fakeApk = dir.filePath("Omarlexy.apk");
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

        // 1. HEAD /omarlexy.apk returns 200 OK with full Content-Length and no body
        const QByteArray headResp = httpExchange("HEAD /omarlexy.apk HTTP/1.1\r\nHost: localhost\r\n\r\n");
        QVERIFY(headResp.startsWith("HTTP/1.1 200 OK"));
        QVERIFY(headResp.contains("Content-Length: " + QByteArray::number(apkData.size())));
        QVERIFY(headResp.contains("Accept-Ranges: bytes"));

        // 2. Range GET /omarlexy.apk returns 206 Partial Content with exact slice
        const QByteArray rangeResp = httpExchange(
            "GET /omarlexy.apk?v=1 HTTP/1.1\r\nHost: localhost\r\nRange: bytes=0-9\r\n\r\n");
        QVERIFY(rangeResp.startsWith("HTTP/1.1 206 Partial Content"));
        const int sep = rangeResp.indexOf("\r\n\r\n");
        QVERIFY(sep > 0);
        QCOMPARE(rangeResp.mid(sep + 4), apkData.left(10));

        // 3. Full GET /omarlexy.apk streams all bytes cleanly
        const QByteArray fullResp = httpExchange("GET /omarlexy.apk HTTP/1.1\r\nHost: localhost\r\n\r\n");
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
            "POST /api/upload?name=note.txt HTTP/1.1\r\nHost: localhost\r\nX-Omarlexy-Token: "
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

        const QByteArray prevPlayer = qgetenv("OMARLEXY_CALL_RING_PLAYER");
        const auto restoreEnv = qScopeGuard([&]() {
            if (prevPlayer.isEmpty())
                qunsetenv("OMARLEXY_CALL_RING_PLAYER");
            else
                qputenv("OMARLEXY_CALL_RING_PLAYER", prevPlayer);
        });
        qputenv("OMARLEXY_CALL_RING_PLAYER", fakePlayer.toUtf8());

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
};

QTEST_MAIN(OmarlexyTests)
#include "omarlexy_tests.moc"

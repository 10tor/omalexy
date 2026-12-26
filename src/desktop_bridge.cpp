#include "desktop_bridge.h"

#include <QBuffer>
#include <QClipboard>
#include <QCoreApplication>
#include <QCryptographicHash>
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusArgument>
#include <QDBusMessage>
#include <QDBusObjectPath>
#include <QDBusPendingCall>
#include <QDBusReply>
#include <QDBusUnixFileDescriptor>
#include <QDBusVariant>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>
#include <QDateTime>
#include <QDesktopServices>
#include <QDir>
#include <QElapsedTimer>
#include <QFile>
#include <QFileInfo>
#include <QGuiApplication>
#include <QHash>
#include <QImage>
#include <QLocalSocket>
#include <QTimer>
#include <cstring>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMimeData>
#include <QMutexLocker>
#include <memory>
#include <QPointer>
#include <QRegularExpression>
#include <QSaveFile>
#include <QSet>
#include <QStandardPaths>
#include <QThread>
#include <QThreadPool>
#include <QUrl>
#include <QUuid>
#include <QtMath>
#include <cstring>

namespace {

QByteArray makeChimeWav() {
    const int sampleRate = 22050;
    const int durationMs = 700;
    const int totalSamples = (sampleRate * durationMs) / 1000;
    QByteArray pcm(totalSamples * 2, Qt::Uninitialized);
    auto *samples = reinterpret_cast<qint16 *>(pcm.data());

    for (int i = 0; i < totalSamples; ++i) {
        const double t = static_cast<double>(i) / sampleRate;
        const double freq = (t < 0.35) ? 880.0 : 1174.66;
        const double env = qExp(-t * 4.0);
        const double val = qSin(2.0 * M_PI * freq * t) * env * 18000.0;
        samples[i] = static_cast<qint16>(qBound(-32767.0, val, 32767.0));
    }

    QByteArray wav;
    wav.reserve(44 + pcm.size());
    auto appendU32 = [&](quint32 v) { wav.append(reinterpret_cast<const char *>(&v), 4); };
    auto appendU16 = [&](quint16 v) { wav.append(reinterpret_cast<const char *>(&v), 2); };

    wav.append("RIFF", 4);
    appendU32(static_cast<quint32>(36 + pcm.size()));
    wav.append("WAVEfmt ", 8);
    appendU32(16);
    appendU16(1);
    appendU16(1);
    appendU32(sampleRate);
    appendU32(sampleRate * 2);
    appendU16(2);
    appendU16(16);
    wav.append("data", 4);
    appendU32(static_cast<quint32>(pcm.size()));
    wav.append(pcm);
    return wav;
}

QVariantMap queryMprisPlayer(QDBusConnection &bus, const QString &svc) {
    QVariantMap out;
    out.insert("service", svc);

    QDBusMessage propsMsg = QDBusMessage::createMethodCall(
        svc, "/org/mpris/MediaPlayer2", "org.freedesktop.DBus.Properties", "GetAll");
    propsMsg << QStringLiteral("org.mpris.MediaPlayer2.Player");
    QDBusMessage reply = bus.call(propsMsg, QDBus::Block, 250);
    if (reply.type() != QDBusMessage::ReplyMessage || reply.arguments().isEmpty())
        return out;

    const QVariantMap props = qdbus_cast<QVariantMap>(reply.arguments().constFirst());
    const QString status = props.value("PlaybackStatus").toString();
    const QVariantMap meta = qdbus_cast<QVariantMap>(props.value("Metadata"));
    const QString title = meta.value("xesam:title").toString();
    QString artist = meta.value("xesam:artist").toStringList().join(", ");
    if (artist.isEmpty())
        artist = meta.value("xesam:artist").toString();

    // Friendly player identity
    QString player = svc.mid(QStringLiteral("org.mpris.MediaPlayer2.").size()).section('.', 0, 0);
    QDBusMessage rootMsg = QDBusMessage::createMethodCall(
        svc, "/org/mpris/MediaPlayer2", "org.freedesktop.DBus.Properties", "Get");
    rootMsg << QStringLiteral("org.mpris.MediaPlayer2") << QStringLiteral("Identity");
    QDBusMessage rootReply = bus.call(rootMsg, QDBus::Block, 150);
    if (rootReply.type() == QDBusMessage::ReplyMessage && !rootReply.arguments().isEmpty()) {
        const QString id = rootReply.arguments().constFirst().value<QDBusVariant>().variant().toString();
        if (!id.isEmpty())
            player = id;
    }

    out.insert("player", player);
    out.insert("status", status);
    out.insert("title", title);
    out.insert("artist", artist);
    out.insert("album", meta.value("xesam:album").toString());
    out.insert("trackId", meta.value("mpris:trackid").value<QDBusObjectPath>().path());
    const qint64 lengthUs = meta.value("mpris:length").toLongLong();
    const qint64 posUs = props.value("Position").toLongLong();
    out.insert("durationMs", lengthUs > 0 ? static_cast<qint64>(lengthUs / 1000) : 0);
    out.insert("positionMs", posUs > 0 ? static_cast<qint64>(posUs / 1000) : 0);
    out.insert("canNext", props.value("CanGoNext", true).toBool());
    out.insert("canPrev", props.value("CanGoPrevious", true).toBool());
    out.insert("canSeek", props.value("CanSeek", false).toBool());
    out.insert("valid", !status.isEmpty());
    return out;
}

QString pickPrimaryMprisService(QDBusConnection &bus, QVariantMap *bestStateOut = nullptr) {
    if (!bus.isConnected() || !bus.interface())
        return QString();
    const QStringList services = bus.interface()->registeredServiceNames().value();
    QString bestSvc;
    QVariantMap bestState;
    int bestScore = -1;

    for (const QString &svc : services) {
        if (!svc.startsWith("org.mpris.MediaPlayer2."))
            continue;
        const QVariantMap st = queryMprisPlayer(bus, svc);
        if (!st.value("valid").toBool())
            continue;
        int score = 0;
        const QString status = st.value("status").toString();
        if (status == QLatin1String("Playing"))
            score += 100;
        else if (status == QLatin1String("Paused"))
            score += 50;
        if (!st.value("title").toString().isEmpty())
            score += 10;
        if (score > bestScore) {
            bestScore = score;
            bestSvc = svc;
            bestState = st;
        }
    }
    if (bestStateOut)
        *bestStateOut = bestState;
    return bestSvc;
}

// Detach the finished slot and clear the member before waitForFinished(),
// since waitForFinished() emits finished() synchronously on the same thread.
void stopOwnedProcess(QProcess *&slot, QObject *receiver, bool gracefulTerminate, int waitMs) {
    QProcess *proc = slot;
    if (!proc)
        return;
    slot = nullptr;
    proc->disconnect(receiver);
    if (proc->state() != QProcess::NotRunning) {
        if (gracefulTerminate) {
            proc->terminate();
            if (!proc->waitForFinished(waitMs)) {
                proc->kill();
                proc->waitForFinished(100);
            }
        } else {
            proc->kill();
            if (waitMs > 0)
                proc->waitForFinished(waitMs);
        }
    }
    proc->deleteLater();
}

} // namespace

static void scheduleVaapiProbe();

DesktopBridge::DesktopBridge(const QString &configDir, QObject *parent)
    : QObject(parent), m_configDir(configDir), m_omarchyMenuState(std::make_shared<OmarchyMenuCache>()) {
    refreshTools();
    loadCustomCommands();

    if (qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")) {
        scheduleOmarchyMenuRefresh();
        scheduleVaapiProbe();
    }

    connect(&m_screenTimer, &QTimer::timeout, this, &DesktopBridge::captureNextScreenFrame);
    m_callRingTimer.setInterval(1800);
    connect(&m_callRingTimer, &QTimer::timeout, this, &DesktopBridge::playRingChimeOnce);

    if (qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")) {
        const QString notifDir = QDir::homePath() + QStringLiteral("/.local/state/omarchy/notifications");
        if (QDir(notifDir).exists()) {
            scanNotificationsDirectory(false);
            m_notifWatcher.addPath(notifDir);
            for (const char *f : {"live.json", "history.json"}) {
                const QString fp = notifDir + QLatin1Char('/') + QLatin1String(f);
                if (QFileInfo::exists(fp))
                    m_notifWatcher.addPath(fp);
            }
            connect(&m_notifWatcher, &QFileSystemWatcher::directoryChanged,
                    this, &DesktopBridge::checkDesktopNotifications);
            connect(&m_notifWatcher, &QFileSystemWatcher::fileChanged,
                    this, &DesktopBridge::checkDesktopNotifications);
        }
    }

    if (QClipboard *cb = QGuiApplication::clipboard()) {
        m_lastClipboardText = cb->text();
        connect(cb, &QClipboard::dataChanged, this, &DesktopBridge::onClipboardChanged);
    }
    m_clipboardPool.setMaxThreadCount(1);
}

DesktopBridge::~DesktopBridge() {
    ++m_clipboardEncodeSeq;
    m_clipboardPool.clear();
    m_clipboardPool.waitForDone();
    closeIncomingCallNotification();
    stopCallRing();
    stopLiveScreen();
    stopVirtualWebcam();
    stopWifiPhoneMic();
    stopLaptopAudioForward();
    stopSidecar();
    stopScrcpy();
}

QString DesktopBridge::findAdbBinary() const {
    if (const QString inPath = QStandardPaths::findExecutable("adb"); !inPath.isEmpty())
        return inPath;
    const QString sdkAdb = QDir::homePath() + "/Android/Sdk/platform-tools/adb";
    if (QFileInfo::exists(sdkAdb) && QFileInfo(sdkAdb).isExecutable())
        return sdkAdb;
    return QString();
}

QString DesktopBridge::findScrcpyBinary() const {
    return QStandardPaths::findExecutable("scrcpy");
}

QString DesktopBridge::findGrimBinary() const {
    return QStandardPaths::findExecutable("grim");
}

QString DesktopBridge::findOmarchyMenuBinary() const {
    if (const QString inPath = QStandardPaths::findExecutable("omarchy-menu"); !inPath.isEmpty())
        return inPath;
    const QString shareBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-menu");
    if (QFileInfo::exists(shareBin) && QFileInfo(shareBin).isExecutable())
        return shareBin;
    return QString();
}

void DesktopBridge::refreshTools() {
    const QString nextAdb = findAdbBinary();
    const QString nextScrcpy = findScrcpyBinary();
    const QString nextGrim = findGrimBinary();
    const QString nextGst = QStandardPaths::findExecutable(QStringLiteral("gst-launch-1.0"));
    const QString nextPwCat = QStandardPaths::findExecutable(QStringLiteral("pw-cat"));
    const QString nextMenu = findOmarchyMenuBinary();
    if (nextAdb != m_adbPath || nextScrcpy != m_scrcpyPath
        || nextGrim != m_grimPath || nextGst != m_gstPath
        || nextPwCat != m_pwCatPath || nextMenu != m_omarchyMenuPath) {
        m_adbPath = nextAdb;
        m_scrcpyPath = nextScrcpy;
        m_grimPath = nextGrim;
        m_gstPath = nextGst;
        m_pwCatPath = nextPwCat;
        m_omarchyMenuPath = nextMenu;
        m_grimAvailableFlag.store(!m_grimPath.isEmpty());
        m_omarchyAvailableFlag.store(!m_omarchyMenuPath.isEmpty());
        emit toolsChanged();
    }
    if (m_adbPath.isEmpty())
        m_adbStatus = tr("ADB not found (install android-tools)");
    else
        m_adbStatus = tr("ADB ready");
    emit adbChanged();
}

void DesktopBridge::setClipboardSyncEnabled(bool enabled) {
    m_clipboardSyncEnabled = enabled;
}

void DesktopBridge::setClipboardText(const QString &text) {
    QClipboard *cb = QGuiApplication::clipboard();
    if (!cb || text == m_lastClipboardText)
        return;
    m_suppressNextClipboard = true;
    m_lastClipboardText = text;
    cb->setText(text);
}

QString DesktopBridge::clipboardText() const {
    QClipboard *cb = QGuiApplication::clipboard();
    return cb ? cb->text() : QString();
}

void DesktopBridge::setClipboardImage(const QByteArray &pngBytes, const QString &hashHex) {
    if (pngBytes.isEmpty())
        return;
    const bool looksJpeg = pngBytes.size() >= 2
        && static_cast<unsigned char>(pngBytes[0]) == 0xFF
        && static_cast<unsigned char>(pngBytes[1]) == 0xD8;
    QImage img = QImage::fromData(pngBytes, looksJpeg ? "JPEG" : "PNG");
    if (img.isNull())
        img = QImage::fromData(pngBytes);
    if (img.isNull())
        return;
    const QString h = hashHex.isEmpty()
        ? QString::fromLatin1(QCryptographicHash::hash(pngBytes, QCryptographicHash::Sha256).toHex())
        : hashHex;
    if (h == m_lastClipboardImageHash)
        return;
    QClipboard *cb = QGuiApplication::clipboard();
    if (!cb)
        return;
    m_suppressNextClipboard = true;
    ++m_clipboardEncodeSeq;
    m_lastClipboardImageHash = h;
    cb->setImage(img);
}

static QByteArray encodeClipboardImagePng(QImage img) {
    if (img.isNull())
        return {};
    if (img.width() > 2560 || img.height() > 2560)
        img = img.scaled(2560, 2560, Qt::KeepAspectRatio, Qt::SmoothTransformation);
    QByteArray out;
    QBuffer buf(&out);
    buf.open(QIODevice::WriteOnly);
    img.save(&buf, "PNG");
    return out;
}

QByteArray DesktopBridge::clipboardImagePng() const {
    QClipboard *cb = QGuiApplication::clipboard();
    if (!cb)
        return {};
    const QMimeData *md = cb->mimeData();
    if (!md || !md->hasImage())
        return {};
    QImage img = qvariant_cast<QImage>(md->imageData());
    if (img.isNull())
        img = cb->image();
    return encodeClipboardImagePng(std::move(img));
}

void DesktopBridge::onClipboardChanged() {
    if (!m_clipboardSyncEnabled)
        return;
    QClipboard *cb = QGuiApplication::clipboard();
    if (!cb)
        return;
    if (m_suppressNextClipboard) {
        m_suppressNextClipboard = false;
        ++m_clipboardEncodeSeq;
        return;
    }
    const QMimeData *md = cb->mimeData();
    if (md && md->hasImage()) {
        QImage img = qvariant_cast<QImage>(md->imageData());
        if (img.isNull())
            img = cb->image();
        if (!img.isNull()) {
            const quint64 seq = ++m_clipboardEncodeSeq;
            QPointer<DesktopBridge> guard(this);
            m_clipboardPool.start([guard, this, seq, img]() mutable {
                if (seq != m_clipboardEncodeSeq.load())
                    return;
                const QByteArray png = encodeClipboardImagePng(std::move(img));
                if (png.isEmpty() || png.size() > 6 * 1024 * 1024)
                    return;
                const QString hash = QString::fromLatin1(
                    QCryptographicHash::hash(png, QCryptographicHash::Sha256).toHex());
                if (seq != m_clipboardEncodeSeq.load())
                    return;
                QMetaObject::invokeMethod(this, [guard, seq, png, hash]() {
                    if (!guard || seq != guard->m_clipboardEncodeSeq.load())
                        return;
                    if (hash == guard->m_lastClipboardImageHash)
                        return;
                    guard->m_lastClipboardImageHash = hash;
                    emit guard->clipboardImageChangedByUser(png, hash);
                }, Qt::QueuedConnection);
            });
            return;
        }
    }
    const QString text = cb->text();
    if (text.isEmpty() || text == m_lastClipboardText)
        return;
    ++m_clipboardEncodeSeq;
    m_lastClipboardText = text;
    emit clipboardChangedByUser(text);
}

void DesktopBridge::checkDesktopNotifications() {
    const QString notifDir = QDir::homePath() + QStringLiteral("/.local/state/omarchy/notifications");
    for (const char *f : {"live.json", "history.json"}) {
        const QString fp = notifDir + QLatin1Char('/') + QLatin1String(f);
        if (QFileInfo::exists(fp) && !m_notifWatcher.files().contains(fp))
            m_notifWatcher.addPath(fp);
    }
    scanNotificationsDirectory(true);
}

void DesktopBridge::scanNotificationsDirectory(bool emitNew) {
    const QString notifDir = QDir::homePath() + QStringLiteral("/.local/state/omarchy/notifications");
    const qint64 nowSec = QDateTime::currentSecsSinceEpoch();
    for (const char *fname : {"live.json", "history.json"}) {
        QFile f(notifDir + QLatin1Char('/') + QLatin1String(fname));
        if (!f.open(QIODevice::ReadOnly))
            continue;
        const QJsonArray arr = QJsonDocument::fromJson(f.readAll()).array();
        for (const QJsonValue &v : arr) {
            const QJsonObject o = v.toObject();
            const QString key = o.value("key").toString();
            if (key.isEmpty() || m_seenDesktopNotifKeys.contains(key))
                continue;
            m_seenDesktopNotifKeys.insert(key);
            if (!emitNew)
                continue;

            const QString app = o.value("app").toString();
            if (app.startsWith(QLatin1String("Omalexy"), Qt::CaseInsensitive))
                continue;
            const double ts = o.value("ts").toDouble(0.0);
            if (ts > 0.0 && (nowSec - static_cast<qint64>(ts)) > 20)
                continue;
            const QString title = o.value("summary").toString();
            const QString body = o.value("body").toString();
            if (title.isEmpty() && body.isEmpty())
                continue;
            emit laptopNotificationReceived(QVariantMap{
                {"key", key},
                {"app", app.isEmpty() ? QStringLiteral("Omarchy") : app},
                {"title", title},
                {"body", body},
            });
        }
    }
    if (m_seenDesktopNotifKeys.size() > 600) {
        auto it = m_seenDesktopNotifKeys.begin();
        for (int i = 0; i < 200 && it != m_seenDesktopNotifKeys.end(); ++i)
            it = m_seenDesktopNotifKeys.erase(it);
    }
}

void DesktopBridge::setAppNotificationMuted(const QString &appName, bool muted) {
    const QString key = appName.trimmed().toLower();
    if (key.isEmpty())
        return;
    if (muted)
        m_mutedNotificationApps.insert(key);
    else
        m_mutedNotificationApps.remove(key);
}

bool DesktopBridge::isAppNotificationMuted(const QString &appName) const {
    return m_mutedNotificationApps.contains(appName.trimmed().toLower());
}

QStringList DesktopBridge::mutedNotificationApps() const {
    return m_mutedNotificationApps.values();
}

void DesktopBridge::showDesktopNotification(const QString &appName, const QString &title, const QString &body) {
    if (!m_desktopNotificationPopups)
        return;
    const QString appKey = appName.trimmed().toLower();
    if (!appKey.isEmpty() && m_mutedNotificationApps.contains(appKey))
        return;

    // 15s dedup cooldown prevents repetitive toast spam from chat/background updates.
    const qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
    const QString sig = appKey + QLatin1Char('\n') + title.trimmed() + QLatin1Char('\n') + body.trimmed();
    if (m_recentNotifPopupsMs.contains(sig) && (nowMs - m_recentNotifPopupsMs.value(sig)) < 15000)
        return;
    m_recentNotifPopupsMs.insert(sig, nowMs);
    if (m_recentNotifPopupsMs.size() > 64)
        m_recentNotifPopupsMs.clear();

    const QString bin = QStandardPaths::findExecutable("notify-send");
    if (bin.isEmpty())
        return;
    const QString sender = appName.isEmpty() ? QStringLiteral("Omalexy") : QStringLiteral("Omalexy · %1").arg(appName);
    QProcess::startDetached(bin, {
        "-a", sender,
        "-i", QStringLiteral("omalexy"),
        "-h", QStringLiteral("string:desktop-entry:omalexy"),
        "-h", QStringLiteral("boolean:transient:true"),
        QStringLiteral("--"),
        title.isEmpty() ? sender : title,
        body,
    });
}

void DesktopBridge::showOtpNotification(const QString &code, const QString &sender,
                                        const QString &appName, bool autoCopy) {
    const QString cleanCode = code.trimmed();
    if (cleanCode.isEmpty())
        return;
    if (autoCopy) {
        setClipboardText(cleanCode);
        QTimer::singleShot(60000, this, [this, cleanCode]() {
            if (QClipboard *cb = QGuiApplication::clipboard()) {
                if (cb->text() == cleanCode) {
                    m_suppressNextClipboard = true;
                    m_lastClipboardText.clear();
                    cb->clear();
                }
            }
        });
    }
    const QString src = !sender.trimmed().isEmpty()
        ? sender.trimmed()
        : (!appName.trimmed().isEmpty() ? appName.trimmed() : QStringLiteral("Phone"));
    showDesktopNotification(
        QStringLiteral("OTP"),
        tr("Code %1 copied").arg(cleanCode),
        tr("From %1 (auto-clears in 60s)").arg(src));
}

bool DesktopBridge::desktopDnd() const {
    return m_desktopDnd;
}

void DesktopBridge::setDesktopDnd(bool enabled) {
    if (m_desktopDnd != enabled) {
        m_desktopDnd = enabled;
        emit desktopDndChanged(enabled);
    }
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    QString shellBin = QStandardPaths::findExecutable(QStringLiteral("omarchy-shell"));
    if (shellBin.isEmpty() && QFileInfo::exists(QStringLiteral("/usr/share/omarchy/bin/omarchy-shell")))
        shellBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-shell");
    if (!shellBin.isEmpty()) {
        QProcess p;
        p.start(shellBin, {QStringLiteral("notifications"), QStringLiteral("setDnd"),
                           enabled ? QStringLiteral("true") : QStringLiteral("false")});
        p.waitForFinished(350);
        QProcess::startDetached(shellBin, {QStringLiteral("-q"), QStringLiteral("omarchy.indicators"), QStringLiteral("refresh")});
    }
}

void DesktopBridge::showIncomingCallNotification(const QString &caller,
                                                 std::function<void(const QString &action)> onAction) {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    const QString who = caller.trimmed().isEmpty() ? tr("Unknown caller") : caller.trimmed();

    QDBusConnection bus = QDBusConnection::sessionBus();
    if (bus.isConnected()) {
        if (!m_callNotifSignalsConnected) {
            bus.connect(QStringLiteral("org.freedesktop.Notifications"),
                        QStringLiteral("/org/freedesktop/Notifications"),
                        QStringLiteral("org.freedesktop.Notifications"),
                        QStringLiteral("ActionInvoked"),
                        this, SLOT(onNotificationActionInvoked(quint32,QString)));
            bus.connect(QStringLiteral("org.freedesktop.Notifications"),
                        QStringLiteral("/org/freedesktop/Notifications"),
                        QStringLiteral("org.freedesktop.Notifications"),
                        QStringLiteral("NotificationClosed"),
                        this, SLOT(onNotificationClosed(quint32,quint32)));
            m_callNotifSignalsConnected = true;
        }

        m_callNotifCallback = std::move(onAction);

        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.freedesktop.Notifications"),
            QStringLiteral("/org/freedesktop/Notifications"),
            QStringLiteral("org.freedesktop.Notifications"),
            QStringLiteral("Notify"));
        const QStringList actions = {
            QStringLiteral("answer"), tr("Answer Call"),
            QStringLiteral("decline"), tr("Decline"),
        };
        QVariantMap hints;
        hints.insert(QStringLiteral("urgency"), QVariant::fromValue(static_cast<uchar>(2)));
        hints.insert(QStringLiteral("category"), QStringLiteral("call.incoming"));
        msg << QStringLiteral("Omalexy · Phone Call")
            << m_callNotifId
            << QStringLiteral("phone-call")
            << tr("Incoming Call")
            << who
            << actions
            << hints
            << 0;
        const QDBusMessage reply = bus.call(msg, QDBus::Block, 300);
        if (reply.type() == QDBusMessage::ReplyMessage && !reply.arguments().isEmpty()) {
            m_callNotifId = reply.arguments().constFirst().toUInt();
            return;
        }
    }

    const QString bin = QStandardPaths::findExecutable("notify-send");
    if (bin.isEmpty())
        return;
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [proc, cb = m_callNotifCallback](int, QProcess::ExitStatus) {
                const QString chosen = QString::fromUtf8(proc->readAllStandardOutput()).trimmed();
                proc->deleteLater();
                if ((chosen == QLatin1String("answer") || chosen == QLatin1String("decline")) && cb)
                    cb(chosen);
            });
    proc->start(bin, {
        "-u", "critical",
        "-a", QStringLiteral("Omalexy · Phone Call"),
        "-A", QStringLiteral("answer=%1").arg(tr("Answer Call")),
        "-A", QStringLiteral("decline=%1").arg(tr("Decline")),
        QStringLiteral("--"),
        tr("Incoming Call"),
        who,
    });
    if (!proc->waitForStarted(200))
        proc->deleteLater();
}

void DesktopBridge::closeIncomingCallNotification() {
    if (m_callNotifId == 0)
        return;
    const quint32 id = m_callNotifId;
    m_callNotifId = 0;
    QDBusConnection bus = QDBusConnection::sessionBus();
    if (bus.isConnected()) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.freedesktop.Notifications"),
            QStringLiteral("/org/freedesktop/Notifications"),
            QStringLiteral("org.freedesktop.Notifications"),
            QStringLiteral("CloseNotification"));
        msg << id;
        bus.asyncCall(msg);
    }
}

void DesktopBridge::onNotificationActionInvoked(quint32 id, const QString &actionKey) {
    if (id != m_callNotifId || id == 0)
        return;
    m_callNotifId = 0;
    if ((actionKey == QLatin1String("answer") || actionKey == QLatin1String("decline")) && m_callNotifCallback)
        m_callNotifCallback(actionKey);
}

void DesktopBridge::onNotificationClosed(quint32 id, quint32) {
    if (id == m_callNotifId)
        m_callNotifId = 0;
}

QString DesktopBridge::ensureChimeWavPath() const {
    QDir dir(m_configDir);
    dir.mkpath(".");
    const QString wavPath = dir.filePath("chime.wav");
    if (!QFileInfo::exists(wavPath)) {
        QSaveFile f(wavPath);
        if (f.open(QIODevice::WriteOnly)) {
            f.write(makeChimeWav());
            f.commit();
        }
    }
    return wavPath;
}

void DesktopBridge::playRingChimeOnce() {
    const QString overridePlayer = qEnvironmentVariable("OMALEXY_CALL_RING_PLAYER");
    if (overridePlayer.isEmpty() && qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    QString player = overridePlayer;
    if (player.isEmpty()) {
        player = !QStandardPaths::findExecutable("pw-play").isEmpty()
            ? QStandardPaths::findExecutable("pw-play")
            : QStandardPaths::findExecutable("paplay");
    }
    if (player.isEmpty())
        return;
    if (m_callRingProc && m_callRingProc->state() != QProcess::NotRunning)
        return;
    const QString wavPath = ensureChimeWavPath();
    auto *proc = new QProcess(this);
    m_callRingProc = proc;
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
                if (m_callRingProc == proc)
                    m_callRingProc = nullptr;
                proc->deleteLater();
            });
    proc->start(player, {wavPath});
    if (!proc->waitForStarted(200)) {
        if (m_callRingProc == proc)
            m_callRingProc = nullptr;
        proc->deleteLater();
    }
}

void DesktopBridge::startCallRing() {
    if (qEnvironmentVariableIsEmpty("OMALEXY_CALL_RING_PLAYER")
        && qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    if (!m_callRingTimer.isActive()) {
        m_callRingTimer.start();
        playRingChimeOnce();
    }
}

void DesktopBridge::stopCallRing() {
    m_callRingTimer.stop();
    stopOwnedProcess(m_callRingProc, this, false, 100);
    closeIncomingCallNotification();
}

void DesktopBridge::pauseMediaForCall() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    if (!m_pausedMprisService.isEmpty())
        return;
    QDBusConnection bus = QDBusConnection::sessionBus();
    QVariantMap state;
    const QString svc = pickPrimaryMprisService(bus, &state);
    if (svc.isEmpty() || state.value(QStringLiteral("status")).toString() != QLatin1String("Playing"))
        return;
    QDBusMessage msg = QDBusMessage::createMethodCall(
        svc,
        QStringLiteral("/org/mpris/MediaPlayer2"),
        QStringLiteral("org.mpris.MediaPlayer2.Player"),
        QStringLiteral("Pause"));
    bus.asyncCall(msg);
    m_pausedMprisService = svc;
}

void DesktopBridge::resumeMediaAfterCall() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    if (m_pausedMprisService.isEmpty())
        return;
    const QString svc = m_pausedMprisService;
    m_pausedMprisService.clear();
    QDBusConnection bus = QDBusConnection::sessionBus();
    if (!bus.isConnected())
        return;
    QDBusMessage msg = QDBusMessage::createMethodCall(
        svc,
        QStringLiteral("/org/mpris/MediaPlayer2"),
        QStringLiteral("org.mpris.MediaPlayer2.Player"),
        QStringLiteral("Play"));
    bus.asyncCall(msg);
}

void DesktopBridge::ringLaptop() {
    showDesktopNotification(QStringLiteral("Find My Laptop"),
                            tr("Find My Laptop"),
                            tr("Your paired device pinged this laptop."));

    const QString player = !QStandardPaths::findExecutable("pw-play").isEmpty()
        ? QStandardPaths::findExecutable("pw-play")
        : QStandardPaths::findExecutable("paplay");
    if (!player.isEmpty()) {
        QProcess::startDetached(player, {ensureChimeWavPath()});
    }
}

void DesktopBridge::openSafeUrl(const QString &url) {
    const QUrl parsed = QUrl::fromUserInput(url.trimmed());
    if (!parsed.isValid())
        return;
    const QString scheme = parsed.scheme().toLower();
    if (scheme != QLatin1String("http") && scheme != QLatin1String("https")) {
        emit statusMessage(tr("Blocked unsafe URL scheme: %1").arg(scheme), true);
        return;
    }
    QDesktopServices::openUrl(parsed);
}

QString DesktopBridge::activeMediaSummary() const {
    QMutexLocker locker(&m_mediaMutex);
    return m_activeMediaSummary;
}

QVariantMap DesktopBridge::readMediaState() {
    QDBusConnection bus = QDBusConnection::sessionBus();
    QVariantMap state;
    pickPrimaryMprisService(bus, &state);
    const QString title = state.value("title").toString();
    const QString artist = state.value("artist").toString();
    const QString player = state.value("player").toString();
    const QString status = state.value("status").toString();
    QString summary;
    if (!title.isEmpty()) {
        summary = artist.isEmpty() ? title : QStringLiteral("%1 — %2").arg(title, artist);
        if (!player.isEmpty())
            summary += QStringLiteral(" (%1 · %2)").arg(player, status);
    } else if (!player.isEmpty()) {
        summary = QStringLiteral("%1 (%2)").arg(player, status);
    }
    bool changed = false;
    {
        QMutexLocker locker(&m_mediaMutex);
        if (summary != m_activeMediaSummary) {
            m_activeMediaSummary = summary;
            changed = true;
        }
    }
    if (changed)
        emit mediaChanged();
    return state;
}

namespace {

bool readProcCpuSample(quint64 &totalOut, quint64 &idleOut) {
    QFile statFile("/proc/stat");
    if (!statFile.open(QIODevice::ReadOnly))
        return false;
    const QString line = QString::fromLatin1(statFile.readLine()).trimmed();
    const QStringList parts = line.split(QLatin1Char(' '), Qt::SkipEmptyParts);
    if (parts.size() < 5 || parts[0] != QLatin1String("cpu"))
        return false;
    // Sum the first 8 jiffy columns (user..steal); guest columns (9+) are already included in user/nice.
    const int limit = qMin(parts.size(), 9);
    quint64 total = 0;
    for (int i = 1; i < limit; ++i)
        total += parts[i].toULongLong();
    const quint64 idle = parts[4].toULongLong() + (parts.size() > 5 ? parts[5].toULongLong() : 0);
    totalOut = total;
    idleOut = idle;
    return total > 0;
}

int readCpuTemperatureC() {
    QDir thermDir("/sys/class/thermal");
    if (!thermDir.exists())
        return -1;
    int fallbackTempC = -1;
    static const QStringList kPreferred = {"x86_pkg_temp", "TCPU", "k10temp", "zenpower", "cpu_thermal"};
    for (const QString &zone : thermDir.entryList({"thermal_zone*"}, QDir::Dirs)) {
        QFile typeF(thermDir.filePath(zone + "/type"));
        QFile tempF(thermDir.filePath(zone + "/temp"));
        if (!typeF.open(QIODevice::ReadOnly) || !tempF.open(QIODevice::ReadOnly))
            continue;
        const QString type = QString::fromLatin1(typeF.readAll()).trimmed();
        bool ok = false;
        const long milli = QString::fromLatin1(tempF.readAll()).trimmed().toLong(&ok);
        if (!ok || milli <= 0 || milli >= 130000)
            continue;
        const int degC = static_cast<int>(qRound(milli / 1000.0));
        if (kPreferred.contains(type, Qt::CaseInsensitive))
            return degC;
        if (type.contains(QStringLiteral("acpit"), Qt::CaseInsensitive) && degC > fallbackTempC)
            fallbackTempC = degC;
    }
    return fallbackTempC;
}

void populateBatteryAndAc(QVariantMap &stats) {
    QDir psDir("/sys/class/power_supply");
    if (!psDir.exists())
        return;

    bool acOnline = false;
    bool hasAc = false;
    for (const QString &entry : psDir.entryList({"AC*", "ADP*", "ACAD*"}, QDir::Dirs)) {
        QFile f(psDir.filePath(entry + "/online"));
        if (f.open(QIODevice::ReadOnly)) {
            hasAc = true;
            if (QString::fromLatin1(f.readAll()).trimmed() == QLatin1String("1"))
                acOnline = true;
        }
    }
    if (hasAc)
        stats.insert("acOnline", acOnline);

    quint64 sumEnergyNow = 0;
    quint64 sumEnergyFull = 0;
    double sumPowerWatts = 0.0;
    int batCount = 0;
    int sumCapacity = 0;
    QString primaryStatus;

    for (const QString &entry : psDir.entryList({"BAT*"}, QDir::Dirs)) {
        QFile cap(psDir.filePath(entry + "/capacity"));
        if (!cap.open(QIODevice::ReadOnly))
            continue;
        bool capOk = false;
        const int pct = QString::fromLatin1(cap.readAll()).trimmed().toInt(&capOk);
        if (!capOk)
            continue;
        ++batCount;
        sumCapacity += qBound(0, pct, 100);

        QFile st(psDir.filePath(entry + "/status"));
        if (st.open(QIODevice::ReadOnly)) {
            const QString s = QString::fromLatin1(st.readAll()).trimmed();
            if (primaryStatus.isEmpty() || s.compare(QLatin1String("Charging"), Qt::CaseInsensitive) == 0
                || s.compare(QLatin1String("Discharging"), Qt::CaseInsensitive) == 0) {
                primaryStatus = s;
            }
        }

        QFile en(psDir.filePath(entry + "/energy_now"));
        QFile ef(psDir.filePath(entry + "/energy_full"));
        if (en.open(QIODevice::ReadOnly) && ef.open(QIODevice::ReadOnly)) {
            const quint64 nowVal = QString::fromLatin1(en.readAll()).trimmed().toULongLong();
            const quint64 fullVal = QString::fromLatin1(ef.readAll()).trimmed().toULongLong();
            if (fullVal > 0) {
                sumEnergyNow += nowVal;
                sumEnergyFull += fullVal;
            }
        }

        QFile pwr(psDir.filePath(entry + "/power_now"));
        if (pwr.open(QIODevice::ReadOnly)) {
            const quint64 uW = QString::fromLatin1(pwr.readAll()).trimmed().toULongLong();
            sumPowerWatts += static_cast<double>(uW) / 1000000.0;
        }
    }

    if (batCount > 0) {
        const int pct = sumEnergyFull > 0
            ? qBound(0, static_cast<int>(qRound(100.0 * sumEnergyNow / static_cast<double>(sumEnergyFull))), 100)
            : qRound(static_cast<double>(sumCapacity) / batCount);
        stats.insert("batteryPercent", pct);
        if (!primaryStatus.isEmpty())
            stats.insert("batteryStatus", primaryStatus);
        if (sumPowerWatts > 0.05)
            stats.insert("batteryWatts", qRound(sumPowerWatts * 10.0) / 10.0);
    }
}

void waitAllConcurrent(const QList<QProcess *> &procs, int budgetMs) {
    QElapsedTimer timer;
    timer.start();
    for (QProcess *p : procs) {
        if (!p || p->state() == QProcess::NotRunning)
            continue;
        const int rem = qMax(10, budgetMs - static_cast<int>(timer.elapsed()));
        p->waitForFinished(rem);
        if (p->state() != QProcess::NotRunning) {
            p->kill();
            p->waitForFinished(50);
        }
    }
}

QString cachedExecutable(const QString &name) {
    static QMutex mutex;
    static QHash<QString, QString> cache;
    QMutexLocker locker(&mutex);
    auto it = cache.constFind(name);
    if (it != cache.constEnd())
        return it.value();
    const QString found = QStandardPaths::findExecutable(name);
    if (!found.isEmpty())
        cache.insert(name, found);
    return found;
}

struct ProcNode {
    qint64 pid = 0;
    QString comm;
};

QHash<qint64, QList<ProcNode>> readProcChildrenMap() {
    QHash<qint64, QList<ProcNode>> childrenOf;
    QDir procDir("/proc");
    for (const QString &entry : procDir.entryList(QDir::Dirs | QDir::NoDotAndDotDot)) {
        bool ok = false;
        const qint64 pid = entry.toLongLong(&ok);
        if (!ok || pid <= 1)
            continue;
        QFile f(QStringLiteral("/proc/%1/stat").arg(pid));
        if (!f.open(QIODevice::ReadOnly))
            continue;
        const QString raw = QString::fromLatin1(f.readAll());
        const int openP = raw.indexOf(QLatin1Char('('));
        const int closeP = raw.lastIndexOf(QLatin1Char(')'));
        if (openP < 0 || closeP <= openP + 1)
            continue;
        const QString comm = raw.mid(openP + 1, closeP - openP - 1);
        const QString rest = raw.mid(closeP + 2);
        const qint64 ppid = rest.section(QLatin1Char(' '), 1, 1).toLongLong();
        if (ppid > 0)
            childrenOf[ppid].append({pid, comm});
    }
    return childrenOf;
}

QString findActiveChildReason(qint64 rootPid, const QHash<qint64, QList<ProcNode>> &childrenOf) {
    if (rootPid <= 1)
        return QString();
    static const QSet<QString> kIdleShells = {
        "sh", "bash", "zsh", "fish", "dash", "ksh", "ash", "nu", "elvish", "starship", "tmux"
    };
    QList<qint64> queue{rootPid};
    QSet<qint64> visited{rootPid};
    int hops = 0;
    while (!queue.isEmpty() && hops < 64) {
        const qint64 cur = queue.takeFirst();
        ++hops;
        const auto kids = childrenOf.value(cur);
        for (const ProcNode &k : kids) {
            if (visited.contains(k.pid))
                continue;
            visited.insert(k.pid);
            const QString lower = k.comm.toLower();
            if (!kIdleShells.contains(lower))
                return QStringLiteral("Active process: %1").arg(k.comm);
            queue.append(k.pid);
        }
    }
    return QString();
}

// Walks only the terminal's subtree via /proc/<pid>/task/<pid>/children
// (CONFIG_PROC_CHILDREN) instead of scanning /proc/*/stat for every process.
QString findActiveChildReasonFast(qint64 rootPid, bool *supportedOut) {
    if (supportedOut)
        *supportedOut = false;
    if (rootPid <= 1)
        return QString();
    static const QSet<QString> kIdleShells = {
        "sh", "bash", "zsh", "fish", "dash", "ksh", "ash", "nu", "elvish", "starship", "tmux"
    };
    QFile probe(QStringLiteral("/proc/%1/task/%1/children").arg(rootPid));
    if (!probe.open(QIODevice::ReadOnly))
        return QString();
    if (supportedOut)
        *supportedOut = true;

    QList<qint64> queue{rootPid};
    QSet<qint64> visited{rootPid};
    int hops = 0;
    bool first = true;
    while (!queue.isEmpty() && hops < 64) {
        const qint64 cur = queue.takeFirst();
        ++hops;
        QByteArray raw;
        if (first) {
            raw = probe.readAll();
            probe.close();
            first = false;
        } else {
            QFile cf(QStringLiteral("/proc/%1/task/%1/children").arg(cur));
            if (!cf.open(QIODevice::ReadOnly))
                continue;
            raw = cf.readAll();
        }
        const QList<QByteArray> parts = raw.trimmed().split(' ');
        for (const QByteArray &part : parts) {
            if (part.isEmpty())
                continue;
            bool ok = false;
            const qint64 childPid = part.toLongLong(&ok);
            if (!ok || childPid <= 1 || visited.contains(childPid))
                continue;
            visited.insert(childPid);
            QFile commFile(QStringLiteral("/proc/%1/comm").arg(childPid));
            if (!commFile.open(QIODevice::ReadOnly))
                continue;
            const QString comm = QString::fromLatin1(commFile.readAll()).trimmed();
            if (!comm.isEmpty() && !kIdleShells.contains(comm.toLower()))
                return QStringLiteral("Active process: %1").arg(comm);
            queue.append(childPid);
        }
    }
    return QString();
}

QString hyprlandSocketPath() {
    const QString sig = qEnvironmentVariable("HYPRLAND_INSTANCE_SIGNATURE");
    const QString runtimeDir = qEnvironmentVariable("XDG_RUNTIME_DIR");
    if (sig.isEmpty() || runtimeDir.isEmpty())
        return QString();
    return runtimeDir + QStringLiteral("/hypr/") + sig + QStringLiteral("/.socket.sock");
}

bool queryHyprlandSocket(const QByteArray &command, QByteArray *replyOut, int timeoutMs = 250) {
    const QString sockPath = hyprlandSocketPath();
    if (sockPath.isEmpty())
        return false;
    QLocalSocket sock;
    sock.connectToServer(sockPath, QIODevice::ReadWrite);
    if (!sock.waitForConnected(qMin(100, timeoutMs)))
        return false;
    if (sock.write(command) != command.size())
        return false;
    if (!sock.waitForBytesWritten(qMin(100, timeoutMs)))
        return false;
    QByteArray reply;
    QElapsedTimer timer;
    timer.start();
    while (timer.elapsed() < timeoutMs) {
        const int remain = qMax(1, timeoutMs - static_cast<int>(timer.elapsed()));
        if (sock.bytesAvailable() > 0) {
            reply.append(sock.readAll());
        } else if (!sock.waitForReadyRead(remain)) {
            if (sock.bytesAvailable() > 0)
                reply.append(sock.readAll());
            break;
        }
        if (sock.state() == QLocalSocket::UnconnectedState && sock.bytesAvailable() == 0)
            break;
    }
    if (sock.bytesAvailable() > 0)
        reply.append(sock.readAll());
    if (replyOut)
        *replyOut = reply;
    // Reaching here means the socket connected and the command was fully written;
    // an empty reply is valid in Hyprland's IPC protocol (not a transport failure).
    return true;
}

} // namespace

QVariantMap DesktopBridge::readSystemStats() {
    QVariantMap stats;
    QVariantMap mediaState;
    bool mediaRead = false;

    // 1. CPU usage from /proc/stat delta (narrow lock: never hold m_statsMutex
    // across msleep, subprocess waits, or D-Bus probes).
    int cpuPercent = 0;
    {
        QMutexLocker statsLocker(&m_statsMutex);
        if (m_prevCpuTotal == 0) {
            quint64 t1 = 0, i1 = 0, t2 = 0, i2 = 0;
            if (readProcCpuSample(t1, i1)) {
                statsLocker.unlock();
                QThread::msleep(45);
                const bool haveSecond = readProcCpuSample(t2, i2);
                statsLocker.relock();
                if (m_prevCpuTotal == 0) {
                    if (haveSecond && t2 > t1) {
                        const quint64 dTotal = t2 - t1;
                        const quint64 dIdle = i2 >= i1 ? (i2 - i1) : 0;
                        m_lastCpuPercent = qBound(0, static_cast<int>(qRound(100.0 * (dTotal - qMin(dTotal, dIdle)) / static_cast<double>(dTotal))), 100);
                        m_prevCpuTotal = t2;
                        m_prevCpuIdle = i2;
                    } else {
                        m_prevCpuTotal = t1;
                        m_prevCpuIdle = i1;
                    }
                    m_lastCpuSampleMs = QDateTime::currentMSecsSinceEpoch();
                }
            }
        } else {
            const qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
            if (nowMs - m_lastCpuSampleMs >= 400) {
                quint64 total = 0, idle = 0;
                if (readProcCpuSample(total, idle) && total > m_prevCpuTotal) {
                    const quint64 dTotal = total - m_prevCpuTotal;
                    const quint64 dIdle = idle >= m_prevCpuIdle ? (idle - m_prevCpuIdle) : 0;
                    if (dTotal >= 10) {
                        m_lastCpuPercent = qBound(0, static_cast<int>(qRound(100.0 * (dTotal - qMin(dTotal, dIdle)) / static_cast<double>(dTotal))), 100);
                        m_prevCpuTotal = total;
                        m_prevCpuIdle = idle;
                        m_lastCpuSampleMs = nowMs;
                    }
                }
            }
        }
        cpuPercent = m_lastCpuPercent;
    }
    stats.insert("cpuPercent", cpuPercent);

    if (const int tempC = readCpuTemperatureC(); tempC > 0)
        stats.insert("cpuTempC", tempC);

    // Load average & uptime from /proc.
    QFile loadF("/proc/loadavg");
    if (loadF.open(QIODevice::ReadOnly)) {
        const QString first = QString::fromLatin1(loadF.readLine()).section(QLatin1Char(' '), 0, 0);
        bool ok = false;
        const double load1m = first.toDouble(&ok);
        if (ok)
            stats.insert("load1m", qRound(load1m * 100.0) / 100.0);
    }
    QFile upF("/proc/uptime");
    if (upF.open(QIODevice::ReadOnly)) {
        const QString first = QString::fromLatin1(upF.readLine()).section(QLatin1Char(' '), 0, 0);
        bool ok = false;
        const int upSec = static_cast<int>(first.toDouble(&ok));
        if (ok)
            stats.insert("uptimeSec", upSec);
    }

    // 2. Memory usage from /proc/meminfo (readAll because /proc pseudofiles report size 0).
    QFile memFile("/proc/meminfo");
    if (memFile.open(QIODevice::ReadOnly)) {
        quint64 totalKb = 0;
        quint64 availKb = 0;
        quint64 freeKb = 0;
        quint64 buffersKb = 0;
        quint64 cachedKb = 0;
        const QStringList lines = QString::fromLatin1(memFile.readAll()).split(QLatin1Char('\n'), Qt::SkipEmptyParts);
        for (const QString &line : lines) {
            const auto parseVal = [&]() {
                return line.split(QLatin1Char(' '), Qt::SkipEmptyParts).value(1).toULongLong();
            };
            if (line.startsWith("MemTotal:"))
                totalKb = parseVal();
            else if (line.startsWith("MemAvailable:"))
                availKb = parseVal();
            else if (line.startsWith("MemFree:"))
                freeKb = parseVal();
            else if (line.startsWith("Buffers:"))
                buffersKb = parseVal();
            else if (line.startsWith("Cached:"))
                cachedKb = parseVal();
        }
        if (availKb == 0)
            availKb = freeKb + buffersKb + cachedKb;
        if (totalKb > 0) {
            const quint64 usedKb = totalKb > availKb ? totalKb - availKb : 0;
            stats.insert("memUsedMb", static_cast<int>(usedKb / 1024));
            stats.insert("memTotalMb", static_cast<int>(totalKb / 1024));
            stats.insert("memPercent", qBound(0, static_cast<int>(qRound(100.0 * usedKb / static_cast<double>(totalKb))), 100));
        }
    }

    // 3. Battery & AC from /sys/class/power_supply.
    populateBatteryAndAc(stats);

    // 4. Launch external probes concurrently so telemetry never stalls the event loop.
    QProcess wpctlProc;
    QProcess bctlProc;
    QProcess hyprProc;
    QProcess lockProc;
    QList<QProcess *> started;

    const QString wpctl = cachedExecutable("wpctl");
    if (!wpctl.isEmpty()) {
        wpctlProc.start(wpctl, {"get-volume", "@DEFAULT_AUDIO_SINK@"});
        started << &wpctlProc;
    }
    const QString bctl = cachedExecutable("brightnessctl");
    if (!bctl.isEmpty()) {
        bctlProc.start(bctl, {"-m"});
        started << &bctlProc;
    }
    QByteArray hyprRaw;
    bool hyprSocketOk = false;
    QString shellBin = cachedExecutable("omarchy-shell");
    if (shellBin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-shell"))
        shellBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-shell");
    if (!shellBin.isEmpty() && qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")) {
        lockProc.start(shellBin, {"lock", "isLocked"});
        started << &lockProc;
    }

    hyprSocketOk = queryHyprlandSocket(
        QByteArrayLiteral("[[BATCH]]j/activewindow ; j/activeworkspace ; j/workspaces ; j/clients ; j/monitors"),
        &hyprRaw, 250) && !hyprRaw.isEmpty();
    if (!hyprSocketOk) {
        const QString hyprctl = cachedExecutable("hyprctl");
        if (!hyprctl.isEmpty()) {
            hyprProc.start(hyprctl, {"--batch", "j/activewindow ; j/activeworkspace ; j/workspaces ; j/clients ; j/monitors"});
            started << &hyprProc;
        }
    }

    waitAllConcurrent(started, 400);

    if (wpctlProc.isOpen() && wpctlProc.exitStatus() == QProcess::NormalExit) {
        const QString out = QString::fromUtf8(wpctlProc.readAllStandardOutput()).trimmed();
        const QRegularExpression re("Volume:\\s+([0-9.]+)");
        if (const auto m = re.match(out); m.hasMatch())
            stats.insert("volumePercent", qRound(m.captured(1).toDouble() * 100.0));
        stats.insert("muted", out.contains("[MUTED]"));
    }

    if (bctlProc.isOpen() && bctlProc.exitStatus() == QProcess::NormalExit) {
        const QString out = QString::fromUtf8(bctlProc.readAllStandardOutput()).trimmed();
        const QStringList cols = out.split(',');
        if (cols.size() >= 4) {
            QString pctStr = cols[3];
            pctStr.remove('%');
            bool ok = false;
            const int pct = pctStr.toInt(&ok);
            if (ok)
                stats.insert("brightnessPercent", qBound(0, pct, 100));
        }
    }

    if (hyprSocketOk || (hyprProc.isOpen() && hyprProc.exitStatus() == QProcess::NormalExit)) {
        const QByteArray raw = hyprSocketOk ? hyprRaw : hyprProc.readAllStandardOutput();
        // Hyprland separates batch replies with blank lines (`\n\n\n`).
        const QStringList jsonBlocks = QString::fromUtf8(raw).split(QStringLiteral("\n\n\n"), Qt::KeepEmptyParts);

        int activeWs = 1;
        int focusedMonId = 0;
        QString activeAddr;
        if (jsonBlocks.size() >= 1) {
            const QJsonObject aw = QJsonDocument::fromJson(jsonBlocks[0].toUtf8()).object();
            if (!aw.isEmpty()) {
                activeAddr = aw.value("address").toString();
                stats.insert("activeAddress", activeAddr);
                stats.insert("activeWindow", aw.value("title").toString());
                stats.insert("activeClass", aw.value("class").toString());
                const int wsFromWin = aw.value("workspace").toObject().value("id").toInt(0);
                if (wsFromWin > 0)
                    activeWs = wsFromWin;
                focusedMonId = aw.value("monitor").toInt(0);
            }
        }
        if (jsonBlocks.size() >= 2) {
            const QJsonObject aws = QJsonDocument::fromJson(jsonBlocks[1].toUtf8()).object();
            if (aws.contains("id"))
                activeWs = aws.value("id").toInt(activeWs);
            if (aws.contains("monitorID"))
                focusedMonId = aws.value("monitorID").toInt(focusedMonId);
        }
        if (jsonBlocks.size() >= 5) {
            const QJsonArray monArr = QJsonDocument::fromJson(jsonBlocks[4].toUtf8()).array();
            QVariantList monList;
            for (const QJsonValue &v : monArr) {
                const QJsonObject o = v.toObject();
                if (o.value("focused").toBool()) {
                    focusedMonId = o.value("id").toInt(focusedMonId);
                    const int monWs = o.value("activeWorkspace").toObject().value("id").toInt(0);
                    if (monWs > 0)
                        activeWs = monWs;
                }
                monList.append(QVariantMap{
                    {"name", o.value("name").toString()},
                    {"width", o.value("width").toInt()},
                    {"height", o.value("height").toInt()},
                    {"x", o.value("x").toInt()},
                    {"y", o.value("y").toInt()},
                    {"scale", o.value("scale").toDouble(1.0)},
                    {"focused", o.value("focused").toBool()},
                });
            }
            stats.insert("monitors", monList);
        }

        // Omarchy multi-monitor bindings map secondary monitors to 10*monId + 1..9 (e.g. 11..19).
        const int wsBase = (focusedMonId > 0 && activeWs > focusedMonId * 10 && activeWs < focusedMonId * 10 + 10)
            ? focusedMonId * 10
            : (activeWs >= 11 && activeWs <= 99 ? (activeWs / 10) * 10 : 0);
        const auto toSlot = [wsBase](int rawId) {
            return (wsBase > 0 && rawId > wsBase && rawId < wsBase + 10) ? (rawId - wsBase) : rawId;
        };

        stats.insert("focusedMonitorId", focusedMonId);
        stats.insert("workspaceBase", wsBase);
        stats.insert("workspaceId", activeWs);
        stats.insert("workspaceSlot", toSlot(activeWs));

        if (jsonBlocks.size() >= 3) {
            const QJsonArray arr = QJsonDocument::fromJson(jsonBlocks[2].toUtf8()).array();
            QHash<int, QJsonObject> occupied;
            int maxSlot = 6;
            for (const QJsonValue &v : arr) {
                const QJsonObject o = v.toObject();
                const int id = o.value("id").toInt();
                if (id <= 0)
                    continue;
                occupied.insert(id, o);
                if (wsBase == 0 ? (id <= 9) : (id > wsBase && id < wsBase + 10))
                    maxSlot = qMax(maxSlot, id - wsBase);
            }
            QVariantList wsList;
            QSet<int> addedIds;
            for (int slot = 1; slot <= maxSlot; ++slot) {
                const int rawId = wsBase + slot;
                const QJsonObject o = occupied.value(rawId);
                wsList.append(QVariantMap{
                    {"id", rawId},
                    {"slot", slot},
                    {"name", o.value("name").toString(QString::number(slot))},
                    {"windows", o.value("windows").toInt(0)},
                    {"active", rawId == activeWs},
                });
                addedIds.insert(rawId);
            }
            QList<int> extraIds = occupied.keys();
            std::sort(extraIds.begin(), extraIds.end());
            for (int id : extraIds) {
                if (addedIds.contains(id))
                    continue;
                const QJsonObject o = occupied.value(id);
                wsList.append(QVariantMap{
                    {"id", id},
                    {"slot", id},
                    {"name", o.value("name").toString(QString::number(id))},
                    {"windows", o.value("windows").toInt(0)},
                    {"active", id == activeWs},
                });
            }
            stats.insert("workspaces", wsList);
        }

        if (jsonBlocks.size() >= 4) {
            const QJsonArray arr = QJsonDocument::fromJson(jsonBlocks[3].toUtf8()).array();
            QHash<qint64, QList<ProcNode>> procKids;
            bool procKidsLoaded = false;
            mediaState = readMediaState();
            mediaRead = true;
            const bool mediaPlayingNow = mediaState.value("status").toString().compare(QLatin1String("Playing"), Qt::CaseInsensitive) == 0;
            const QString mediaTitleNow = mediaState.value("title").toString();

            struct ClientItem {
                int wsId;
                int history;
                QVariantMap map;
            };
            QList<ClientItem> items;
            QHash<QString, QString> nextWindowBusy;
            for (const QJsonValue &v : arr) {
                const QJsonObject o = v.toObject();
                const QString addr = o.value("address").toString();
                const QString title = o.value("title").toString();
                if (addr.isEmpty() || title.isEmpty())
                    continue;
                const int wsId = o.value("workspace").toObject().value("id").toInt();
                if (wsId <= 0)
                    continue;
                const QString appCls = o.value("class").toString();
                const qint64 pid = static_cast<qint64>(o.value("pid").toDouble(0));
                const bool isTerminal = appCls == QLatin1String("org.omarchy.agent")
                    || appCls.contains(QLatin1String("foot"), Qt::CaseInsensitive)
                    || appCls.contains(QLatin1String("kitty"), Qt::CaseInsensitive)
                    || appCls.contains(QLatin1String("alacritty"), Qt::CaseInsensitive)
                    || appCls.contains(QLatin1String("ghostty"), Qt::CaseInsensitive)
                    || appCls.contains(QLatin1String("wezterm"), Qt::CaseInsensitive);

                QString busyReason;
                if (isTerminal) {
                    bool fastOk = false;
                    busyReason = findActiveChildReasonFast(pid, &fastOk);
                    if (!fastOk) {
                        if (!procKidsLoaded) {
                            procKids = readProcChildrenMap();
                            procKidsLoaded = true;
                        }
                        busyReason = findActiveChildReason(pid, procKids);
                    }
                } else if (mediaPlayingNow && !mediaTitleNow.isEmpty()
                           && title.contains(mediaTitleNow, Qt::CaseInsensitive)) {
                    busyReason = QStringLiteral("Playing media: %1").arg(mediaTitleNow);
                } else if (title.contains(QLatin1String("unsaved"), Qt::CaseInsensitive)
                           || title.startsWith(QLatin1String("*"))
                           || title.contains(QLatin1String("● "))) {
                    busyReason = QStringLiteral("Unsaved changes");
                }
                const bool busy = !busyReason.isEmpty();
                if (busy)
                    nextWindowBusy.insert(addr, busyReason);

                items.append({wsId, o.value("focusHistoryID").toInt(999), QVariantMap{
                    {"address", addr},
                    {"title", title},
                    {"appClass", appCls},
                    {"workspaceId", wsId},
                    {"slot", toSlot(wsId)},
                    {"active", !activeAddr.isEmpty() && addr == activeAddr},
                    {"busy", busy},
                    {"busyReason", busyReason},
                }});
            }
            {
                QMutexLocker busyLocker(&m_statsMutex);
                m_cachedWindowBusy.swap(nextWindowBusy);
            }
            std::sort(items.begin(), items.end(), [](const ClientItem &a, const ClientItem &b) {
                if (a.wsId != b.wsId)
                    return a.wsId < b.wsId;
                return a.history < b.history;
            });
            QVariantList winList;
            for (int i = 0; i < items.size() && i < 25; ++i)
                winList.append(items[i].map);
            stats.insert("windows", winList);
        }
    }

    // Active MPRIS media state.
    if (!mediaRead)
        mediaState = readMediaState();
    stats.insert("media", mediaState);

    // Omarchy state indicators.
    const QString stayAwakeFlag = QDir::homePath() + "/.local/state/omarchy/indicators/stay-awake";
    stats.insert("stayAwake", QFileInfo::exists(stayAwakeFlag));
    bool dndOn = false;
    QFile quietF(QDir::homePath() + "/.local/state/omarchy/notifications/quiet.json");
    if (quietF.open(QIODevice::ReadOnly)) {
        const QJsonObject qObj = QJsonDocument::fromJson(quietF.readAll()).object();
        dndOn = qObj.value("dnd").toBool(false);
    }
    stats.insert("dnd", dndOn);
    stats.insert("liveScreenStreaming", m_liveScreenFlag.load());
    stats.insert("omarchyAvailable", m_omarchyAvailableFlag.load());
    stats.insert("grimAvailable", m_grimAvailableFlag.load());
    const bool locked = lockProc.isOpen()
        && lockProc.exitStatus() == QProcess::NormalExit
        && QString::fromUtf8(lockProc.readAllStandardOutput()).trimmed() == QLatin1String("true");
    stats.insert("laptopLocked", locked);

    return stats;
}

void DesktopBridge::setVolume(int percent) {
    const QString wpctl = QStandardPaths::findExecutable("wpctl");
    if (wpctl.isEmpty())
        return;
    const int clamped = qBound(0, percent, 150);
    QProcess::startDetached(wpctl, {"set-volume", "@DEFAULT_AUDIO_SINK@", QStringLiteral("%1%").arg(clamped)});
}

void DesktopBridge::adjustVolume(int deltaPercent) {
    const QString wpctl = QStandardPaths::findExecutable("wpctl");
    if (wpctl.isEmpty() || deltaPercent == 0)
        return;
    const QString arg = deltaPercent > 0
        ? QStringLiteral("%1%+").arg(qMin(50, deltaPercent))
        : QStringLiteral("%1%-").arg(qMin(50, -deltaPercent));
    QProcess::startDetached(wpctl, {"set-volume", "@DEFAULT_AUDIO_SINK@", arg});
}

void DesktopBridge::toggleMute() {
    const QString wpctl = QStandardPaths::findExecutable("wpctl");
    if (wpctl.isEmpty())
        return;
    QProcess::startDetached(wpctl, {"set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"});
}

void DesktopBridge::setBrightness(int percent) {
    const QString bin = QStandardPaths::findExecutable("brightnessctl");
    if (bin.isEmpty())
        return;
    const int clamped = qBound(5, percent, 100);
    QProcess::startDetached(bin, {"set", QStringLiteral("%1%").arg(clamped)});
}

void DesktopBridge::adjustBrightness(int deltaPercent) {
    const QString bin = QStandardPaths::findExecutable("brightnessctl");
    if (bin.isEmpty() || deltaPercent == 0)
        return;
    const QString arg = deltaPercent > 0
        ? QStringLiteral("+%1%").arg(qMin(50, deltaPercent))
        : QStringLiteral("%1%-").arg(qMin(50, -deltaPercent));
    QProcess::startDetached(bin, {"set", arg});
}

void DesktopBridge::mediaAction(const QString &action) {
    QDBusConnection bus = QDBusConnection::sessionBus();
    const QString svc = pickPrimaryMprisService(bus);

    if (!svc.isEmpty()) {
        if (action == QLatin1String("seek_forward") || action == QLatin1String("seek_backward")) {
            const qint64 offsetUs = (action == QLatin1String("seek_forward")) ? 10000000LL : -10000000LL;
            QDBusMessage msg = QDBusMessage::createMethodCall(
                svc, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "Seek");
            msg << offsetUs;
            bus.asyncCall(msg);
            readMediaState();
            return;
        }

        QString method;
        if (action == QLatin1String("play_pause"))
            method = QStringLiteral("PlayPause");
        else if (action == QLatin1String("play"))
            method = QStringLiteral("Play");
        else if (action == QLatin1String("pause"))
            method = QStringLiteral("Pause");
        else if (action == QLatin1String("next"))
            method = QStringLiteral("Next");
        else if (action == QLatin1String("previous"))
            method = QStringLiteral("Previous");
        else if (action == QLatin1String("stop"))
            method = QStringLiteral("Stop");

        if (!method.isEmpty()) {
            QDBusMessage msg = QDBusMessage::createMethodCall(
                svc, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", method);
            bus.call(msg, QDBus::Block, 250);
            readMediaState();
            return;
        }
    }

    // Fallback to playerctl if installed.
    if (const QString pctl = QStandardPaths::findExecutable("playerctl"); !pctl.isEmpty()) {
        if (action == QLatin1String("play_pause"))
            QProcess::startDetached(pctl, {"play-pause"});
        else if (action == QLatin1String("next"))
            QProcess::startDetached(pctl, {"next"});
        else if (action == QLatin1String("previous"))
            QProcess::startDetached(pctl, {"previous"});
        else if (action == QLatin1String("stop"))
            QProcess::startDetached(pctl, {"stop"});
        else if (action == QLatin1String("seek_forward"))
            QProcess::startDetached(pctl, {"position", "10+"});
        else if (action == QLatin1String("seek_backward"))
            QProcess::startDetached(pctl, {"position", "10-"});
    }
}

void DesktopBridge::seekMediaTo(qint64 positionMs) {
    const qint64 clampedMs = qMax<qint64>(0, positionMs);
    const qint64 targetUs = clampedMs * 1000LL;
    QDBusConnection bus = QDBusConnection::sessionBus();
    QVariantMap best;
    const QString svc = pickPrimaryMprisService(bus, &best);

    if (!svc.isEmpty()) {
        const QString trackId = best.value("trackId").toString();
        if (!trackId.isEmpty()) {
            QDBusMessage msg = QDBusMessage::createMethodCall(
                svc, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "SetPosition");
            msg << QVariant::fromValue(QDBusObjectPath(trackId)) << targetUs;
            bus.call(msg, QDBus::Block, 200);
        } else {
            const qint64 currentUs = best.value("positionMs").toLongLong() * 1000LL;
            QDBusMessage msg = QDBusMessage::createMethodCall(
                svc, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "Seek");
            msg << (targetUs - currentUs);
            bus.call(msg, QDBus::Block, 200);
        }
        readMediaState();
        return;
    }

    if (const QString pctl = QStandardPaths::findExecutable("playerctl"); !pctl.isEmpty()) {
        QProcess::startDetached(pctl, {"position", QString::number(clampedMs / 1000.0, 'f', 1)});
    }
}

namespace {

bool runHyprDispatch(const QString &luaExpr, const QStringList &classicArgs) {
    auto isReplyOk = [](const QByteArray &raw) {
        const QString reply = QString::fromUtf8(raw).trimmed();
        return !reply.contains(QLatin1String("error"), Qt::CaseInsensitive)
            && !reply.contains(QLatin1String("unknown"), Qt::CaseInsensitive);
    };

    auto tryCall = [&](const QStringList &args) {
        QByteArray sockReply;
        if (queryHyprlandSocket(args.join(QLatin1Char(' ')).toUtf8(), &sockReply, 250))
            return isReplyOk(sockReply);
        const QString hyprctl = cachedExecutable("hyprctl");
        if (hyprctl.isEmpty())
            return false;
        QProcess p;
        p.start(hyprctl, args);
        if (!p.waitForFinished(250) || p.exitStatus() != QProcess::NormalExit || p.exitCode() != 0)
            return false;
        return isReplyOk(p.readAllStandardOutput() + p.readAllStandardError());
    };

    if (!luaExpr.isEmpty() && tryCall({"dispatch", luaExpr}))
        return true;
    return !classicArgs.isEmpty() && tryCall(QStringList{"dispatch"} + classicArgs);
}

} // namespace

void DesktopBridge::switchWorkspace(int workspaceId) {
    if (workspaceId < 1 || workspaceId > 99)
        return;
    runHyprDispatch(QStringLiteral("hl.dsp.focus({ workspace = %1 })").arg(workspaceId),
                    {"workspace", QString::number(workspaceId)});
}

static QString sanitizeHyprWindowAddress(const QString &address) {
    QString clean = address.trimmed();
    if (clean.startsWith(QLatin1String("address:")))
        clean = clean.mid(8);
    static const QRegularExpression kHexAddr(QStringLiteral("^0x[0-9a-fA-F]{1,16}$"));
    if (!kHexAddr.match(clean).hasMatch())
        return {};
    return QStringLiteral("address:%1").arg(clean);
}

void DesktopBridge::focusWindow(const QString &address) {
    const QString prefixed = sanitizeHyprWindowAddress(address);
    if (prefixed.isEmpty())
        return;
    runHyprDispatch(QStringLiteral("hl.dsp.focus({ window = \"%1\" })").arg(prefixed),
                    {"focuswindow", prefixed});
}

void DesktopBridge::moveWindowToWorkspace(const QString &address, int workspaceId) {
    if (workspaceId < 1 || workspaceId > 99)
        return;
    const QString clean = address.trimmed();
    if (clean.isEmpty()) {
        runHyprDispatch(QStringLiteral("hl.dsp.window.move({ workspace = \"%1\", follow = true })").arg(workspaceId),
                        {"movetoworkspace", QString::number(workspaceId)});
        return;
    }
    const QString prefixed = sanitizeHyprWindowAddress(clean);
    if (prefixed.isEmpty())
        return;
    runHyprDispatch(
        QStringLiteral("hl.dsp.window.move({ workspace = \"%1\", follow = true, window = \"%2\" })")
            .arg(workspaceId)
            .arg(prefixed),
        {"movetoworkspace", QStringLiteral("%1,%2").arg(workspaceId).arg(prefixed)});
}

QString DesktopBridge::windowBusyReason(const QString &address) const {
    QMutexLocker locker(&m_statsMutex);
    return m_cachedWindowBusy.value(address.trimmed());
}

void DesktopBridge::windowAction(const QString &action) {
    if (action == QLatin1String("fullscreen")) {
        runHyprDispatch(QStringLiteral("hl.dsp.window.fullscreen({ mode = \"fullscreen\" })"),
                        {"fullscreen", "0"});
    } else if (action == QLatin1String("float")) {
        runHyprDispatch(QStringLiteral("hl.dsp.window.float({ action = \"toggle\" })"),
                        {"togglefloating"});
    } else if (action == QLatin1String("close")) {
        runHyprDispatch(QStringLiteral("hl.dsp.window.close()"),
                        {"killactive"});
    }
}

void DesktopBridge::quickToggle(const QString &toggleId) {
    if (toggleId == QLatin1String("nightlight")) {
        QString bin = QStandardPaths::findExecutable("omarchy-toggle-nightlight");
        if (bin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-toggle-nightlight"))
            bin = QStringLiteral("/usr/share/omarchy/bin/omarchy-toggle-nightlight");
        if (!bin.isEmpty())
            QProcess::startDetached(bin, {});
    } else if (toggleId == QLatin1String("idle")) {
        QString bin = QStandardPaths::findExecutable("omarchy-toggle-idle");
        if (bin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-toggle-idle"))
            bin = QStringLiteral("/usr/share/omarchy/bin/omarchy-toggle-idle");
        if (!bin.isEmpty()) {
            QProcess p;
            p.start(bin, {});
            p.waitForFinished(300);
        }
    } else if (toggleId == QLatin1String("dnd")) {
        QString shellBin = QStandardPaths::findExecutable("omarchy-shell");
        if (shellBin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-shell"))
            shellBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-shell");
        if (!shellBin.isEmpty()) {
            QProcess p;
            p.start(shellBin, {"notifications", "toggleDnd"});
            p.waitForFinished(350);
            QProcess::startDetached(shellBin, {"-q", "omarchy.indicators", "refresh"});
            return;
        }
        QString bin = QStandardPaths::findExecutable("omarchy-toggle-notification-silencing");
        if (bin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-toggle-notification-silencing"))
            bin = QStringLiteral("/usr/share/omarchy/bin/omarchy-toggle-notification-silencing");
        if (!bin.isEmpty()) {
            QProcess p;
            p.start(bin, {});
            p.waitForFinished(350);
        }
    } else if (toggleId == QLatin1String("lock")) {
        lockScreen();
    } else if (toggleId == QLatin1String("suspend")) {
        const QString bin = QStandardPaths::findExecutable("systemctl");
        if (!bin.isEmpty())
            QProcess::startDetached(bin, {"suspend"});
    }
}

void DesktopBridge::powerAction(const QString &action) {
    if (action == QLatin1String("lock")) {
        lockScreen();
    } else if (action == QLatin1String("suspend")) {
        if (const QString bin = cachedExecutable("systemctl"); !bin.isEmpty())
            QProcess::startDetached(bin, {"suspend"});
    } else if (action == QLatin1String("reboot")) {
        if (const QString bin = cachedExecutable("systemctl"); !bin.isEmpty())
            QProcess::startDetached(bin, {"reboot"});
    } else if (action == QLatin1String("logout")) {
        runHyprDispatch(QString(), {"exit"});
    }
}

void DesktopBridge::launchDesktopApp(const QString &appId) {
    const QString id = appId.trimmed().toLower();
    const QString uwsm = cachedExecutable("uwsm-app");
    const QString term = cachedExecutable("xdg-terminal-exec");
    const QString xdgOpen = cachedExecutable("xdg-open");
    auto spawn = [&](const QString &cmd, const QStringList &args) {
        if (!uwsm.isEmpty())
            QProcess::startDetached(uwsm, QStringList{"--", cmd} + args);
        else
            QProcess::startDetached(cmd, args);
    };
    if (id == QLatin1String("terminal") && !term.isEmpty()) {
        spawn(term, {});
    } else if (id == QLatin1String("browser") && !xdgOpen.isEmpty()) {
        spawn(xdgOpen, {"https://"});
    } else if (id == QLatin1String("files") && !xdgOpen.isEmpty()) {
        spawn(xdgOpen, {QDir::homePath()});
    } else if (id == QLatin1String("editor") && !term.isEmpty()) {
        spawn(term, {"-e", "nvim"});
    }
}

namespace {

QString findBrowserWindowOnWorkspace(int workspaceId) {
    if (workspaceId <= 0)
        return {};
    QByteArray raw;
    if (!queryHyprlandSocket(QByteArrayLiteral("j/clients"), &raw, 250) || raw.isEmpty()) {
        const QString hyprctl = cachedExecutable(QStringLiteral("hyprctl"));
        if (hyprctl.isEmpty())
            return {};
        QProcess p;
        p.start(hyprctl, {QStringLiteral("clients"), QStringLiteral("-j")});
        if (!p.waitForFinished(250) || p.exitCode() != 0)
            return {};
        raw = p.readAllStandardOutput();
    }
    const QJsonArray arr = QJsonDocument::fromJson(raw).array();
    for (const QJsonValue &v : arr) {
        const QJsonObject obj = v.toObject();
        const int wsId = obj.value(QStringLiteral("workspace")).toObject().value(QStringLiteral("id")).toInt(-1);
        const QString cls = obj.value(QStringLiteral("class")).toString().toLower();
        if (wsId == workspaceId && (cls.contains("brave") || cls.contains("chromium") || cls.contains("chrome"))) {
            return obj.value(QStringLiteral("address")).toString();
        }
    }
    return {};
}

QString resolveDesktopBrowserBin() {
    for (const QString &name : {QStringLiteral("brave"), QStringLiteral("chromium"), QStringLiteral("google-chrome-stable"), QStringLiteral("firefox")}) {
        const QString bin = QStandardPaths::findExecutable(name);
        if (!bin.isEmpty())
            return bin;
    }
    return {};
}

QStringList splitDesktopExec(const QString &execLine) {
    QStringList parts;
    QString cur;
    bool inQuotes = false;
    QChar quoteChar;
    for (const QChar c : execLine) {
        if (inQuotes) {
            if (c == quoteChar) {
                inQuotes = false;
            } else {
                cur.append(c);
            }
        } else if (c == QLatin1Char('"') || c == QLatin1Char('\'')) {
            inQuotes = true;
            quoteChar = c;
        } else if (c.isSpace()) {
            if (!cur.isEmpty()) {
                if (!cur.startsWith(QLatin1Char('%')))
                    parts << cur;
                cur.clear();
            }
        } else {
            cur.append(c);
        }
    }
    if (!cur.isEmpty() && !cur.startsWith(QLatin1Char('%')))
        parts << cur;
    return parts;
}

} // namespace

bool DesktopBridge::openUrlOnWorkspace(const QString &url, int workspaceId) {
    const QUrl parsed = QUrl::fromUserInput(url.trimmed());
    if (!parsed.isValid())
        return false;
    const QString scheme = parsed.scheme().toLower();
    if (scheme != QLatin1String("http") && scheme != QLatin1String("https"))
        return false;
    const QString cleanUrl = parsed.toString();

    const QString browserBin = resolveDesktopBrowserBin();
    if (browserBin.isEmpty()) {
        if (workspaceId > 0)
            switchWorkspace(workspaceId);
        openSafeUrl(cleanUrl);
        return true;
    }

    if (workspaceId > 0) {
        const QString existingWin = findBrowserWindowOnWorkspace(workspaceId);
        switchWorkspace(workspaceId);
        if (!existingWin.isEmpty()) {
            focusWindow(existingWin);
            QTimer::singleShot(50, this, [browserBin, cleanUrl]() {
                QProcess::startDetached(browserBin, {cleanUrl});
            });
        } else {
            QTimer::singleShot(60, this, [browserBin, cleanUrl]() {
                QProcess::startDetached(browserBin, {QStringLiteral("--new-window"), cleanUrl});
            });
        }
        return true;
    }

    QProcess::startDetached(browserBin, {cleanUrl});
    return true;
}

bool DesktopBridge::launchAppByNameOnWorkspace(const QString &appQuery, int workspaceId) {
    const QString needle = appQuery.trimmed().toLower();
    if (needle.isEmpty())
        return false;

    auto launchCommand = [this, workspaceId](const QString &bin, const QStringList &args) {
        if (workspaceId > 0) {
            switchWorkspace(workspaceId);
            QTimer::singleShot(60, this, [bin, args]() {
                QProcess::startDetached(bin, args);
            });
        } else {
            QProcess::startDetached(bin, args);
        }
    };

    if (needle == QLatin1String("brave") || needle == QLatin1String("brave browser") || needle == QLatin1String("browser")) {
        const QString browserBin = resolveDesktopBrowserBin();
        if (!browserBin.isEmpty()) {
            launchCommand(browserBin, workspaceId > 0 ? QStringList{QStringLiteral("--new-window")} : QStringList{});
            return true;
        }
    }
    if (needle == QLatin1String("terminal") || needle == QLatin1String("console")) {
        const QString term = QStandardPaths::findExecutable(QStringLiteral("xdg-terminal-exec"));
        if (!term.isEmpty()) {
            launchCommand(term, {});
            return true;
        }
    }
    if (needle == QLatin1String("files") || needle == QLatin1String("file manager")) {
        const QString xdgOpen = QStandardPaths::findExecutable(QStringLiteral("xdg-open"));
        if (!xdgOpen.isEmpty()) {
            launchCommand(xdgOpen, {QDir::homePath()});
            return true;
        }
    }

    const QStringList searchDirs{
        QDir::homePath() + QStringLiteral("/.local/share/applications"),
        QStringLiteral("/usr/share/applications"),
    };
    QStringList bestExec;
    for (const QString &dirPath : searchDirs) {
        QDir dir(dirPath);
        if (!dir.exists())
            continue;
        for (const QFileInfo &fi : dir.entryInfoList({QStringLiteral("*.desktop")}, QDir::Files)) {
            QFile f(fi.absoluteFilePath());
            if (!f.open(QIODevice::ReadOnly))
                continue;
            QString name;
            QString execLine;
            bool hidden = false;
            bool inEntry = false;
            while (!f.atEnd()) {
                const QString line = QString::fromUtf8(f.readLine()).trimmed();
                if (line.startsWith(QLatin1Char('['))) {
                    if (inEntry)
                        break;
                    inEntry = (line == QLatin1String("[Desktop Entry]"));
                    continue;
                }
                if (!inEntry)
                    continue;
                if (line.startsWith(QLatin1String("Name=")) && name.isEmpty())
                    name = line.mid(5).trimmed();
                else if (line.startsWith(QLatin1String("Exec=")) && execLine.isEmpty())
                    execLine = line.mid(5).trimmed();
                else if (line == QLatin1String("NoDisplay=true") || line == QLatin1String("Hidden=true"))
                    hidden = true;
            }
            if (hidden || name.isEmpty() || execLine.isEmpty())
                continue;
            const QString lowName = name.toLower();
            if (lowName == needle || lowName.contains(needle)) {
                bestExec = splitDesktopExec(execLine);
                if (!bestExec.isEmpty() && lowName == needle)
                    break;
            }
        }
        if (!bestExec.isEmpty())
            break;
    }

    if (bestExec.isEmpty())
        return false;
    const QString bin = bestExec.takeFirst();
    launchCommand(bin, bestExec);
    return true;
}

void DesktopBridge::controlBrowserPlay(const QString &urlMatch, const QString &urlToOpen, int workspaceId,
                                       const QString &query,
                                       std::function<void(bool ok, const QString &detail)> callback) {
    QString sockPath = QStringLiteral("/tmp/omalexy-%1-browser-bridge.sock").arg(::geteuid());
    const QString xdg = qEnvironmentVariable("XDG_RUNTIME_DIR");
    if (!xdg.isEmpty()) {
        struct stat st{};
        if (::stat(QFile::encodeName(xdg).constData(), &st) == 0
            && S_ISDIR(st.st_mode)
            && st.st_uid == ::geteuid()
            && (st.st_mode & 0022) == 0) {
            sockPath = xdg + QStringLiteral("/omalexy-browser-bridge.sock");
        }
    }
    const bool bridgeLive = QFileInfo::exists(sockPath);

    auto peerUidOk = [](QLocalSocket *s) {
        const qintptr fd = s->socketDescriptor();
        if (fd < 0)
            return false;
        struct ucred cred{};
        socklen_t len = sizeof(cred);
        return ::getsockopt(static_cast<int>(fd), SOL_SOCKET, SO_PEERCRED, &cred, &len) == 0
            && cred.uid == ::geteuid();
    };

    auto sendBridgePlay = [this, sockPath, urlMatch, query, callback, peerUidOk]() {
        auto *sock = new QLocalSocket(this);
        auto buf = std::make_shared<QByteArray>();
        auto done = std::make_shared<bool>(false);
        auto finish = [sock, done, callback](bool ok, const QString &detail) {
            if (*done)
                return;
            *done = true;
            sock->deleteLater();
            callback(ok, detail);
        };

        QTimer::singleShot(9000, sock, [finish]() {
            finish(false, QStringLiteral("Browser control timed out"));
        });
        connect(sock, &QLocalSocket::errorOccurred, sock, [finish, sock](QLocalSocket::LocalSocketError) {
            finish(false, sock->errorString());
        });
        connect(sock, &QLocalSocket::connected, sock, [sock, urlMatch, query, peerUidOk, finish]() {
            if (!peerUidOk(sock)) {
                finish(false, QStringLiteral("Untrusted bridge socket peer UID"));
                sock->abort();
                return;
            }
            const QJsonObject req{
                {QStringLiteral("cmd"), QStringLiteral("search_and_play")},
                {QStringLiteral("query"), query},
                {QStringLiteral("urlMatch"), urlMatch}
            };
            sock->write(QJsonDocument(req).toJson(QJsonDocument::Compact) + '\n');
            sock->flush();
        });
        connect(sock, &QLocalSocket::readyRead, sock, [sock, buf, done, finish]() {
            if (*done)
                return;
            buf->append(sock->readAll());
            const int nl = buf->indexOf('\n');
            if (nl < 0)
                return;
            const QJsonObject obj = QJsonDocument::fromJson(buf->left(nl).trimmed()).object();
            if (obj.value(QStringLiteral("ok")).toBool(false)) {
                const QString played = obj.value(QStringLiteral("played")).toString().trimmed();
                finish(true, played.isEmpty() ? QStringLiteral("Playing now.") : played);
            } else {
                finish(false, obj.value(QStringLiteral("error")).toString(QStringLiteral("Play command failed")));
            }
        });
        sock->connectToServer(sockPath);
    };

    if (!bridgeLive) {
        // Fallback when Brave hasn't reloaded the extension yet: open direct search URL on target workspace.
        QString fallbackUrl = urlToOpen;
        if (urlMatch.contains(QLatin1String("music.youtube")))
            fallbackUrl = QStringLiteral("https://music.youtube.com/search?q=%1").arg(QString::fromUtf8(QUrl::toPercentEncoding(query)));
        else if (urlMatch.contains(QLatin1String("youtube.com")))
            fallbackUrl = QStringLiteral("https://www.youtube.com/results?search_query=%1").arg(QString::fromUtf8(QUrl::toPercentEncoding(query)));
        openUrlOnWorkspace(fallbackUrl, workspaceId);
        callback(false, QStringLiteral("extension_not_connected"));
        return;
    }

    if (workspaceId > 0 || !urlToOpen.isEmpty()) {
        // First ask the live extension if a matching tab already exists; if so reuse it, else open on target workspace.
        auto *probe = new QLocalSocket(this);
        auto pbuf = std::make_shared<QByteArray>();
        auto probeDone = std::make_shared<bool>(false);
        auto claimProbe = [probe, probeDone]() -> bool {
            if (*probeDone)
                return false;
            *probeDone = true;
            probe->deleteLater();
            return true;
        };
        connect(probe, &QLocalSocket::errorOccurred, probe, [this, urlToOpen, workspaceId, sendBridgePlay, claimProbe](QLocalSocket::LocalSocketError) {
            if (!claimProbe())
                return;
            if (!urlToOpen.isEmpty())
                openUrlOnWorkspace(urlToOpen, workspaceId);
            QTimer::singleShot(1100, this, sendBridgePlay);
        });
        connect(probe, &QLocalSocket::connected, probe, [probe, peerUidOk, callback, claimProbe]() {
            if (!peerUidOk(probe)) {
                if (claimProbe()) {
                    probe->abort();
                    callback(false, QStringLiteral("Untrusted bridge socket peer UID"));
                }
                return;
            }
            probe->write("{\"cmd\":\"list_tabs\"}\n");
            probe->flush();
        });
        connect(probe, &QLocalSocket::readyRead, probe, [this, probe, pbuf, probeDone, urlMatch, urlToOpen, workspaceId, sendBridgePlay, claimProbe]() {
            if (*probeDone)
                return;
            pbuf->append(probe->readAll());
            const int nl = pbuf->indexOf('\n');
            if (nl < 0)
                return;
            const QJsonObject obj = QJsonDocument::fromJson(pbuf->left(nl).trimmed()).object();
            if (!claimProbe())
                return;

            bool hasMatchingTab = false;
            for (const QJsonValue &v : obj.value(QStringLiteral("tabs")).toArray()) {
                const QString u = v.toObject().value(QStringLiteral("url")).toString().toLower();
                if (!urlMatch.isEmpty() && u.contains(urlMatch.toLower())) {
                    hasMatchingTab = true;
                    break;
                }
            }
            if (!hasMatchingTab && !urlToOpen.isEmpty()) {
                openUrlOnWorkspace(urlToOpen, workspaceId);
                QTimer::singleShot(1200, this, sendBridgePlay);
            } else {
                if (workspaceId > 0)
                    switchWorkspace(workspaceId);
                QTimer::singleShot(80, this, sendBridgePlay);
            }
        });
        probe->connectToServer(sockPath);
        return;
    }

    sendBridgePlay();
}

QStringList DesktopBridge::readClipboardHistory(int maxItems) const {
    QStringList out;
    QFile f(QDir::homePath() + QStringLiteral("/.local/state/omarchy/clipboard-history.json"));
    if (!f.open(QIODevice::ReadOnly))
        return out;
    const QJsonArray arr = QJsonDocument::fromJson(f.readAll()).array();
    QSet<QString> seen;
    for (const QJsonValue &v : arr) {
        const QJsonObject o = v.toObject();
        if (o.value("type").toString() != QLatin1String("text"))
            continue;
        const QString text = o.value("text").toString();
        const QString trimmed = text.trimmed();
        if (trimmed.isEmpty() || seen.contains(trimmed))
            continue;
        seen.insert(trimmed);
        out.append(text.left(512));
        if (out.size() >= maxItems)
            break;
    }
    return out;
}

void DesktopBridge::lockScreen() {
    const QString omarchyLock = QStandardPaths::findExecutable("omarchy-system-lock");
    if (!omarchyLock.isEmpty()) {
        QProcess::startDetached(omarchyLock, {});
        return;
    }
    const QString hyprlock = QStandardPaths::findExecutable("hyprlock");
    if (!hyprlock.isEmpty()) {
        QProcess::startDetached(hyprlock, {});
        return;
    }
    const QString loginctl = QStandardPaths::findExecutable("loginctl");
    if (!loginctl.isEmpty())
        QProcess::startDetached(loginctl, {"lock-session"});
}

bool DesktopBridge::isScreenLocked() const {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return false;
    QString shellBin = QStandardPaths::findExecutable("omarchy-shell");
    if (shellBin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-shell"))
        shellBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-shell");
    if (shellBin.isEmpty())
        return false;
    QProcess p;
    p.start(shellBin, {"lock", "isLocked"});
    if (!p.waitForFinished(350))
        return false;
    return QString::fromUtf8(p.readAllStandardOutput()).trimmed() == QLatin1String("true");
}

void DesktopBridge::unlockScreenWithPassword(const QString &password) {
    if (password.isEmpty() || !isScreenLocked())
        return;
    QString shellBin = QStandardPaths::findExecutable("omarchy-shell");
    if (shellBin.isEmpty() && QFileInfo::exists("/usr/share/omarchy/bin/omarchy-shell"))
        shellBin = QStringLiteral("/usr/share/omarchy/bin/omarchy-shell");
    if (!shellBin.isEmpty())
        QProcess::startDetached(shellBin, {"lock", "wake"});

    const QString wtype = QStandardPaths::findExecutable("wtype");
    if (wtype.isEmpty())
        return;

    // Wake DPMS and give LockView focus before typing via stdin so the
    // password never appears in /proc/<pid>/cmdline. Custom deleter guarantees
    // the buffer is wiped even if `this` is destroyed before the timer fires.
    auto wipeBytes = [](QByteArray *buf) {
        if (!buf)
            return;
        volatile char *p = buf->data();
        for (qsizetype i = 0; i < buf->size(); ++i)
            p[i] = '\0';
        buf->clear();
        delete buf;
    };
    std::shared_ptr<QByteArray> pwUtf8(new QByteArray(password.toUtf8()), wipeBytes);
    QTimer::singleShot(350, this, [this, wtype, pwUtf8]() {
        // Re-check lock state after the wake delay so we never type the password into an unlocked window.
        if (!isScreenLocked())
            return;
        auto *typeProc = new QProcess(this);
        connect(typeProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                this, [typeProc, wtype](int, QProcess::ExitStatus) {
                    typeProc->deleteLater();
                    QProcess::startDetached(wtype, {"-k", "Return"});
                });
        typeProc->start(wtype, {"-d", "5", "-"});
        if (typeProc->waitForStarted(400)) {
            typeProc->write(*pwUtf8);
            typeProc->closeWriteChannel();
        } else {
            typeProc->deleteLater();
        }
    });
}

bool DesktopBridge::backgroundServiceEnabled() const {
    const QString userUnitPath = QDir::homePath() + QStringLiteral("/.config/systemd/user/omalexy.service");
    const bool unitExists = QFileInfo::exists(userUnitPath)
        || QFileInfo::exists(QStringLiteral("/usr/local/lib/systemd/user/omalexy.service"))
        || QFileInfo::exists(QStringLiteral("/usr/lib/systemd/user/omalexy.service"));
    const QString enabledLink = QDir::homePath()
        + QStringLiteral("/.config/systemd/user/graphical-session.target.wants/omalexy.service");
    const QString defaultLink = QDir::homePath()
        + QStringLiteral("/.config/systemd/user/default.target.wants/omalexy.service");
    return unitExists
        && (QFileInfo::exists(enabledLink) || QFileInfo::exists(defaultLink));
}

bool DesktopBridge::setBackgroundServiceEnabled(bool enabled, QString *errorOut) {
    const QString unitDir = QDir::homePath() + QStringLiteral("/.config/systemd/user");
    const QString unitPath = unitDir + QStringLiteral("/omalexy.service");
    const QString systemctl = QStandardPaths::findExecutable("systemctl");
    if (systemctl.isEmpty()) {
        if (errorOut)
            *errorOut = QStringLiteral("systemctl not found");
        return false;
    }

    if (enabled) {
        QDir(unitDir).mkpath(".");
        QString binPath = QCoreApplication::applicationFilePath();
        const QString installed = QDir::homePath() + QStringLiteral("/.local/bin/omalexy");
        if (QFileInfo::exists(installed))
            binPath = installed;

        const QString unit = QStringLiteral(
            "[Unit]\n"
            "Description=Omalexy Background Companion Bridge\n"
            "After=graphical-session.target network-online.target\n"
            "PartOf=graphical-session.target\n\n"
            "[Service]\n"
            "Type=simple\n"
            "ExecStart=%1 --daemon\n"
            "Restart=on-failure\n"
            "RestartSec=2\n\n"
            "[Install]\n"
            "WantedBy=graphical-session.target\n").arg(binPath);

        QSaveFile f(unitPath);
        f.setDirectWriteFallback(false);
        if (!f.open(QIODevice::WriteOnly)) {
            if (errorOut)
                *errorOut = QStringLiteral("Failed to write systemd unit file");
            return false;
        }
        f.write(unit.toUtf8());
        if (!f.commit()) {
            if (errorOut)
                *errorOut = QStringLiteral("Failed to commit systemd unit file");
            return false;
        }
        QProcess p1;
        p1.start(systemctl, {"--user", "daemon-reload"});
        p1.waitForFinished(2000);
        // Drop the pre-graphical-session enablement link so the daemon is not
        // also pulled in by default.target before the Wayland socket exists.
        QFile::remove(QDir::homePath()
                      + QStringLiteral("/.config/systemd/user/default.target.wants/omalexy.service"));
        QProcess p2;
        p2.start(systemctl, {"--user", "enable", "omalexy.service"});
        p2.waitForFinished(2000);
        emit statusMessage(tr("Enabled background Omalexy service (stays active when closed or locked)"), false);
        return p2.exitCode() == 0;
    } else {
        QProcess p1;
        p1.start(systemctl, {"--user", "disable", "--now", "omalexy.service"});
        p1.waitForFinished(2000);
        QFile::remove(unitPath);
        QProcess p2;
        p2.start(systemctl, {"--user", "daemon-reload"});
        p2.waitForFinished(2000);
        emit statusMessage(tr("Disabled background Omalexy service"), false);
        return true;
    }
}

void DesktopBridge::captureScreenshot(std::function<void(bool, const QByteArray &, const QString &)> callback) {
    refreshTools();
    if (m_grimPath.isEmpty()) {
        callback(false, QByteArray(), QStringLiteral("grim is not installed"));
        return;
    }
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [proc, callback = std::move(callback)](int code, QProcess::ExitStatus status) mutable {
                const QByteArray png = proc->readAllStandardOutput();
                const QString err = QString::fromUtf8(proc->readAllStandardError()).trimmed();
                proc->deleteLater();
                if (status == QProcess::NormalExit && code == 0 && !png.isEmpty())
                    callback(true, png, QString());
                else
                    callback(false, QByteArray(), err.isEmpty() ? QStringLiteral("Screenshot failed") : err);
            });
    proc->start(m_grimPath, {"-t", "png", "-"});
}

QVariantList DesktopBridge::listMonitors() const {
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    if (m_monitorsCacheMs > 0 && now - m_monitorsCacheMs < 3000)
        return m_monitorsCache;

    QVariantList out;
    QByteArray raw;
    if (!queryHyprlandSocket(QByteArrayLiteral("j/monitors"), &raw, 300) || raw.isEmpty()) {
        const QString hyprctl = cachedExecutable("hyprctl");
        if (hyprctl.isEmpty())
            return out;
        QProcess p;
        p.start(hyprctl, {"monitors", "-j"});
        if (!p.waitForFinished(300))
            return out;
        raw = p.readAllStandardOutput();
    }
    const QJsonArray arr = QJsonDocument::fromJson(raw).array();
    for (const QJsonValue &v : arr) {
        const QJsonObject o = v.toObject();
        out.append(QVariantMap{
            {"name", o.value("name").toString()},
            {"width", o.value("width").toInt()},
            {"height", o.value("height").toInt()},
            {"x", o.value("x").toInt()},
            {"y", o.value("y").toInt()},
            {"scale", o.value("scale").toDouble(1.0)},
            {"focused", o.value("focused").toBool()},
        });
    }
    m_monitorsCache = out;
    m_monitorsCacheMs = now;
    return out;
}

bool DesktopBridge::resolveMonitorExtent(const QString &monitor, double normX, double normY,
                                         double *desktopNormX, double *desktopNormY) const {
    const QVariantList mons = listMonitors();
    if (mons.isEmpty()) {
        *desktopNormX = qBound(0.0, normX, 1.0);
        *desktopNormY = qBound(0.0, normY, 1.0);
        return true;
    }

    int minX = 0;
    int minY = 0;
    int maxX = 0;
    int maxY = 0;
    bool boundsInit = false;
    QVariantMap chosen;

    for (const QVariant &v : mons) {
        const QVariantMap m = v.toMap();
        const int mx = m.value("x").toInt();
        const int my = m.value("y").toInt();
        const double sc = qMax(0.25, m.value("scale", 1.0).toDouble());
        const int mw = qRound(m.value("width").toInt() / sc);
        const int mh = qRound(m.value("height").toInt() / sc);

        if (!boundsInit) {
            minX = mx;
            minY = my;
            maxX = mx + mw;
            maxY = my + mh;
            boundsInit = true;
        } else {
            minX = qMin(minX, mx);
            minY = qMin(minY, my);
            maxX = qMax(maxX, mx + mw);
            maxY = qMax(maxY, my + mh);
        }

        if (!monitor.isEmpty() && m.value("name").toString() == monitor)
            chosen = m;
        else if (monitor.isEmpty() && m.value("focused").toBool())
            chosen = m;
    }

    const int totalW = qMax(1, maxX - minX);
    const int totalH = qMax(1, maxY - minY);

    if (!monitor.isEmpty() && !chosen.isEmpty()) {
        const int mx = chosen.value("x").toInt();
        const int my = chosen.value("y").toInt();
        const double sc = qMax(0.25, chosen.value("scale", 1.0).toDouble());
        const int mw = qRound(chosen.value("width").toInt() / sc);
        const int mh = qRound(chosen.value("height").toInt() / sc);
        const double px = mx + qBound(0.0, normX, 1.0) * mw;
        const double py = my + qBound(0.0, normY, 1.0) * mh;
        *desktopNormX = (px - minX) / totalW;
        *desktopNormY = (py - minY) / totalH;
    } else {
        *desktopNormX = qBound(0.0, normX, 1.0);
        *desktopNormY = qBound(0.0, normY, 1.0);
    }
    return true;
}

QByteArray DesktopBridge::extractLatestJpegFrame(QByteArray *buffer) {
    return extractLatestJpegFrame(buffer, nullptr);
}

QByteArray DesktopBridge::extractLatestJpegFrame(QByteArray *buffer, qsizetype *scanCursor) {
    if (!buffer || buffer->isEmpty()) {
        if (scanCursor)
            *scanCursor = 0;
        return {};
    }
    QByteArray latest;
    qsizetype consumed = 0;
    if (scanCursor && *scanCursor >= 2) {
        if (buffer->startsWith("\xFF\xD8")) {
            const qsizetype eoi = buffer->indexOf("\xFF\xD9", *scanCursor);
            if (eoi < 0) {
                *scanCursor = qMax<qsizetype>(2, buffer->size() - 1);
                return {};
            }
            latest = buffer->mid(0, eoi + 2);
            consumed = eoi + 2;
        }
        *scanCursor = 0;
    }
    while (true) {
        const qsizetype soi = buffer->indexOf("\xFF\xD8", consumed);
        if (soi < 0)
            break;
        const qsizetype eoi = buffer->indexOf("\xFF\xD9", soi + 2);
        if (eoi < 0) {
            if (soi > 0)
                buffer->remove(0, soi);
            if (scanCursor)
                *scanCursor = qMax<qsizetype>(2, buffer->size() - 1);
            return latest;
        }
        latest = buffer->mid(soi, (eoi + 2) - soi);
        consumed = eoi + 2;
    }
    if (scanCursor)
        *scanCursor = 0;
    if (consumed >= buffer->size())
        buffer->clear();
    else if (consumed > 0)
        buffer->remove(0, consumed);
    else if (buffer->size() > 4 * 1024 * 1024)
        buffer->clear();
    return latest;
}

void DesktopBridge::startLiveScreen(const QString &monitor, double scale, int quality, int fps,
                                    std::function<void(const QByteArray &, const QString &)> onFrame) {
    refreshTools();
    stopLiveScreen();

    m_screenMonitor = monitor.trimmed();
    m_screenScale = qBound(0.2, scale, 1.0);
    m_screenQuality = qBound(25, quality, 90);
    m_screenFps = qBound(2, fps, 60);
    m_screenFrameCallback = std::move(onFrame);
    const quint64 seq = ++m_screenStreamSeq;

    // Prefer the persistent PipeWire GStreamer jpegenc pipeline for every frame rate:
    // the grim fallback forks a new process and encodes every frame, so
    // restricting PipeWire to >15 FPS made the default 10 FPS stream 10x
    // heavier. Explicit env overrides remain available for troubleshooting.
    const bool pipewireExplicitlyDisabled = qEnvironmentVariableIsSet("OMALEXY_PIPEWIRE_SCREEN")
        && qEnvironmentVariableIntValue("OMALEXY_PIPEWIRE_SCREEN") == 0;
    const bool grimForced = qEnvironmentVariableIntValue("OMALEXY_GRIM_SCREEN") == 1;
    const bool canPipeWire = !m_gstPath.isEmpty()
        && qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")
        && !pipewireExplicitlyDisabled && !grimForced;

    if (canPipeWire) {
        m_pipewireStreamActive = true;
        m_liveScreenFlag.store(true);
        emit liveScreenChanged();
        startPipeWireScreenCast(seq);
        return;
    }

    if (m_grimPath.isEmpty()) {
        emit statusMessage(tr("grim is not installed for live screen streaming"), true);
        return;
    }
    startGrimScreenLoop();
}

void DesktopBridge::startGrimScreenLoop() {
    if (m_grimPath.isEmpty()) {
        m_pipewireStreamActive = false;
        m_liveScreenFlag.store(false);
        emit liveScreenChanged();
        return;
    }
    m_pipewireStreamActive = false;
    const int grimFps = qBound(2, m_screenFps, 24);
    m_screenTimer.setInterval(1000 / grimFps);
    m_screenTimer.start();
    m_liveScreenFlag.store(true);
    emit liveScreenChanged();
    captureNextScreenFrame();
}

void DesktopBridge::watchPortalRequest(const QString &requestPath,
                                         std::function<void(uint, const QVariantMap &)> cb) {
    m_portalCallbacks.insert(requestPath, std::move(cb));
    QDBusConnection::sessionBus().connect(
        QStringLiteral("org.freedesktop.portal.Desktop"),
        requestPath,
        QStringLiteral("org.freedesktop.portal.Request"),
        QStringLiteral("Response"),
        this,
        SLOT(onPortalResponse(QDBusMessage)));
}

void DesktopBridge::onPortalResponse(const QDBusMessage &msg) {
    const QString path = msg.path();
    auto cb = m_portalCallbacks.take(path);
    QDBusConnection::sessionBus().disconnect(
        QStringLiteral("org.freedesktop.portal.Desktop"),
        path,
        QStringLiteral("org.freedesktop.portal.Request"),
        QStringLiteral("Response"),
        this,
        SLOT(onPortalResponse(QDBusMessage)));
    if (!cb)
        return;
    const uint code = msg.arguments().isEmpty() ? 1U : msg.arguments().at(0).toUInt();
    const QVariantMap res = msg.arguments().size() >= 2
        ? qdbus_cast<QVariantMap>(msg.arguments().at(1))
        : QVariantMap();
    cb(code, res);
}

void DesktopBridge::startPipeWireScreenCast(quint64 seq) {
    QDBusConnection bus = QDBusConnection::sessionBus();
    if (!bus.isConnected()) {
        startGrimScreenLoop();
        return;
    }

    auto fallback = [this, seq]() {
        if (seq != m_screenStreamSeq || !m_pipewireStreamActive)
            return;
        startGrimScreenLoop();
    };

    const QString senderToken = bus.baseService().mid(1).replace('.', '_');
    const QString sessToken = QStringLiteral("omalexy_sc_%1").arg(seq);
    const QString createReqToken = QStringLiteral("omalexy_cr_%1").arg(seq);
    const QString createPath = QStringLiteral("/org/freedesktop/portal/desktop/request/%1/%2").arg(senderToken, createReqToken);

    watchPortalRequest(createPath, [this, seq, senderToken, fallback](uint code, const QVariantMap &res) {
        if (seq != m_screenStreamSeq || !m_pipewireStreamActive || code != 0) {
            fallback();
            return;
        }
        const QString sessionPath = res.value(QStringLiteral("session_handle")).toString();
        if (sessionPath.isEmpty()) {
            fallback();
            return;
        }
        m_screenCastSessionPath = sessionPath;

        const QString selToken = QStringLiteral("omalexy_sel_%1").arg(seq);
        const QString selPath = QStringLiteral("/org/freedesktop/portal/desktop/request/%1/%2").arg(senderToken, selToken);
        watchPortalRequest(selPath, [this, seq, senderToken, sessionPath, fallback](uint scCode, const QVariantMap &) {
            if (seq != m_screenStreamSeq || !m_pipewireStreamActive || scCode != 0) {
                fallback();
                return;
            }

            const QString startToken = QStringLiteral("omalexy_st_%1").arg(seq);
            const QString startPath = QStringLiteral("/org/freedesktop/portal/desktop/request/%1/%2").arg(senderToken, startToken);
            watchPortalRequest(startPath, [this, seq, sessionPath, fallback](uint stCode, const QVariantMap &stRes) {
                if (seq != m_screenStreamSeq || !m_pipewireStreamActive || stCode != 0) {
                    fallback();
                    return;
                }
                const QString newToken = stRes.value(QStringLiteral("restore_token")).toString();
                if (!newToken.isEmpty() && !m_configDir.isEmpty()) {
                    QDir().mkpath(m_configDir);
                    QSaveFile tf(m_configDir + QStringLiteral("/screencast_token"));
                    if (tf.open(QIODevice::WriteOnly)) {
                        tf.write(newToken.toUtf8());
                        tf.commit();
                    }
                }

                quint32 nodeId = 0;
                int srcW = 0;
                int srcH = 0;
                const QVariant streamsVar = stRes.value(QStringLiteral("streams"));
                if (streamsVar.canConvert<QDBusArgument>()) {
                    const QDBusArgument arg = streamsVar.value<QDBusArgument>();
                    arg.beginArray();
                    if (!arg.atEnd()) {
                        arg.beginStructure();
                        QVariantMap props;
                        arg >> nodeId >> props;
                        arg.endStructure();
                        if (props.contains(QStringLiteral("size"))) {
                            const QDBusArgument szArg = props.value(QStringLiteral("size")).value<QDBusArgument>();
                            szArg.beginStructure();
                            szArg >> srcW >> srcH;
                            szArg.endStructure();
                        }
                    }
                    arg.endArray();
                }

                if (nodeId == 0) {
                    fallback();
                    return;
                }

                QDBusMessage openMsg = QDBusMessage::createMethodCall(
                    QStringLiteral("org.freedesktop.portal.Desktop"),
                    QStringLiteral("/org/freedesktop/portal/desktop"),
                    QStringLiteral("org.freedesktop.portal.ScreenCast"),
                    QStringLiteral("OpenPipeWireRemote"));
                openMsg << QDBusObjectPath(sessionPath) << QVariantMap();
                QDBusReply<QDBusUnixFileDescriptor> fdReply = QDBusConnection::sessionBus().call(openMsg, QDBus::Block, 1500);
                if (!fdReply.isValid() || !fdReply.value().isValid()) {
                    fallback();
                    return;
                }
                launchPipeWireMjpegPipeline(seq, fdReply.value().fileDescriptor(), nodeId, srcW, srcH);
            });

            QDBusMessage startMsg = QDBusMessage::createMethodCall(
                QStringLiteral("org.freedesktop.portal.Desktop"),
                QStringLiteral("/org/freedesktop/portal/desktop"),
                QStringLiteral("org.freedesktop.portal.ScreenCast"),
                QStringLiteral("Start"));
            startMsg << QDBusObjectPath(sessionPath) << QString()
                     << QVariantMap{{QStringLiteral("handle_token"), startToken}};
            QDBusConnection::sessionBus().asyncCall(startMsg);
        });

        QVariantMap selOpts{
            {QStringLiteral("handle_token"), selToken},
            {QStringLiteral("types"), static_cast<uint>(1)},
            {QStringLiteral("multiple"), false},
            {QStringLiteral("persist_mode"), static_cast<uint>(2)},
        };
        QFile tf(m_configDir + QStringLiteral("/screencast_token"));
        if (tf.open(QIODevice::ReadOnly)) {
            const QString tok = QString::fromUtf8(tf.readAll()).trimmed();
            if (!tok.isEmpty())
                selOpts.insert(QStringLiteral("restore_token"), tok);
        }
        QDBusMessage selMsg = QDBusMessage::createMethodCall(
            QStringLiteral("org.freedesktop.portal.Desktop"),
            QStringLiteral("/org/freedesktop/portal/desktop"),
            QStringLiteral("org.freedesktop.portal.ScreenCast"),
            QStringLiteral("SelectSources"));
        selMsg << QDBusObjectPath(sessionPath) << selOpts;
        QDBusConnection::sessionBus().asyncCall(selMsg);
    });

    QDBusMessage createMsg = QDBusMessage::createMethodCall(
        QStringLiteral("org.freedesktop.portal.Desktop"),
        QStringLiteral("/org/freedesktop/portal/desktop"),
        QStringLiteral("org.freedesktop.portal.ScreenCast"),
        QStringLiteral("CreateSession"));
    createMsg << QVariantMap{
        {QStringLiteral("handle_token"), createReqToken},
        {QStringLiteral("session_handle_token"), sessToken},
    };
    bus.asyncCall(createMsg);
}

struct VaapiJpegPair {
    QString postproc;
    QString encoder;
};

struct VaapiProbeState {
    QMutex mu;
    VaapiJpegPair cached;
    qint64 lastAttemptMs = 0;
    std::atomic<bool> probing{false};
};

static std::shared_ptr<VaapiProbeState> vaapiProbeState() {
    static auto state = std::make_shared<VaapiProbeState>();
    return state;
}

static void scheduleVaapiProbe() {
    auto state = vaapiProbeState();
    bool expected = false;
    if (!state->probing.compare_exchange_strong(expected, true))
        return;
    QThreadPool::globalInstance()->start([state]() {
        VaapiJpegPair found;
        const bool hasRenderNode = !QDir(QStringLiteral("/dev/dri")).entryList({QStringLiteral("renderD*")}, QDir::System).isEmpty();
        if (hasRenderNode) {
            const QString inspect = QStandardPaths::findExecutable(QStringLiteral("gst-inspect-1.0"));
            if (!inspect.isEmpty()) {
                auto hasElem = [&](const QString &name) {
                    QProcess p;
                    p.start(inspect, {name});
                    if (!p.waitForFinished(500)) {
                        p.kill();
                        p.waitForFinished(100);
                        return false;
                    }
                    return p.exitStatus() == QProcess::NormalExit && p.exitCode() == 0;
                };
                if (hasElem(QStringLiteral("vapostproc")) && hasElem(QStringLiteral("vajpegenc"))) {
                    found = {QStringLiteral("vapostproc"), QStringLiteral("vajpegenc")};
                } else if (hasElem(QStringLiteral("vaapipostproc")) && hasElem(QStringLiteral("vaapijpegenc"))) {
                    found = {QStringLiteral("vaapipostproc"), QStringLiteral("vaapijpegenc")};
                }
            }
        }
        {
            QMutexLocker locker(&state->mu);
            state->cached = found;
            state->lastAttemptMs = QDateTime::currentMSecsSinceEpoch();
        }
        state->probing.store(false);
    });
}

// Never blocks the GUI thread; returns the last probed pair and refreshes
// negative results asynchronously after 60s.
static VaapiJpegPair detectVaapiJpegPair() {
    auto state = vaapiProbeState();
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    VaapiJpegPair result;
    bool needProbe = false;
    {
        QMutexLocker locker(&state->mu);
        result = state->cached;
        if (result.encoder.isEmpty() && (state->lastAttemptMs == 0 || now - state->lastAttemptMs >= 60000)) {
            needProbe = true;
        }
    }
    if (needProbe)
        scheduleVaapiProbe();
    return result;
}

void DesktopBridge::launchPipeWireMjpegPipeline(quint64 seq, int fd, quint32 nodeId, int srcWidth, int srcHeight,
                                                bool allowHardware) {
    if (seq != m_screenStreamSeq || !m_pipewireStreamActive)
        return;

    int monW = srcWidth;
    int monH = srcHeight;
    if (monW <= 0 || monH <= 0) {
        const QVariantList mons = listMonitors();
        for (const QVariant &v : mons) {
            const QVariantMap m = v.toMap();
            if ((!m_screenMonitor.isEmpty() && m.value(QStringLiteral("name")).toString() == m_screenMonitor)
                || (m_screenMonitor.isEmpty() && m.value(QStringLiteral("focused")).toBool())) {
                monW = m.value(QStringLiteral("width")).toInt();
                monH = m.value(QStringLiteral("height")).toInt();
                break;
            }
        }
    }
    if (monW <= 0 || monH <= 0) {
        monW = 1920;
        monH = 1080;
    }

    const int outW = qMax(320, (qRound(monW * m_screenScale) / 2) * 2);
    const int outH = qMax(200, (qRound(monH * m_screenScale) / 2) * 2);
    const int jpegQuality = qBound(25, m_screenQuality, 90);
    const int childFd = ::dup(fd);
    if (childFd < 0) {
        startGrimScreenLoop();
        return;
    }

    const VaapiJpegPair vaapi = allowHardware ? detectVaapiJpegPair() : VaapiJpegPair{};
    struct OwnedFd {
        int fd = -1;
        explicit OwnedFd(int f) : fd(f) {}
        ~OwnedFd() {
            if (fd >= 0)
                ::close(fd);
        }
        void closeNow() {
            if (fd >= 0) {
                ::close(fd);
                fd = -1;
            }
        }
    };
    auto fallbackFd = !vaapi.encoder.isEmpty()
        ? std::make_shared<OwnedFd>(::fcntl(fd, F_DUPFD_CLOEXEC, 0))
        : std::shared_ptr<OwnedFd>{};
    // If duplicating the reserve FD fails, go straight to CPU GStreamer instead of risking grim fallback.
    const bool useHardware = fallbackFd && fallbackFd->fd >= 0;
    auto sawFrame = std::make_shared<bool>(false);

    m_mjpegStreamBuf.clear();
    m_mjpegScanOffset = 0;
    auto *proc = new QProcess(this);
    m_pipewireScreenProc = proc;
    proc->setChildProcessModifier([childFd]() {
        ::fcntl(childFd, F_SETFD, 0);
    });

    // Prefer VA-API scale/encode when available, automatically falling back to CPU GStreamer.
    QStringList args = {
        QStringLiteral("-q"),
        QStringLiteral("pipewiresrc"),
        QStringLiteral("fd=%1").arg(childFd),
        QStringLiteral("path=%1").arg(nodeId),
        QStringLiteral("do-timestamp=true"),
        QStringLiteral("!"), QStringLiteral("videorate"),
        QStringLiteral("!"), QStringLiteral("video/x-raw,framerate=%1/1").arg(m_screenFps),
    };
    if (useHardware) {
        args << QStringLiteral("!") << vaapi.postproc
             << QStringLiteral("!") << QStringLiteral("video/x-raw,width=%1,height=%2").arg(outW).arg(outH)
             << QStringLiteral("!") << vaapi.encoder
             << QStringLiteral("quality=%1").arg(jpegQuality);
    } else {
        args << QStringLiteral("!") << QStringLiteral("videoscale")
             << QStringLiteral("!") << QStringLiteral("video/x-raw,width=%1,height=%2").arg(outW).arg(outH)
             << QStringLiteral("!") << QStringLiteral("videoconvert")
             << QStringLiteral("!") << QStringLiteral("video/x-raw,format=I420")
             << QStringLiteral("!") << QStringLiteral("jpegenc")
             << QStringLiteral("quality=%1").arg(jpegQuality);
    }
    args << QStringLiteral("!") << QStringLiteral("fdsink") << QStringLiteral("fd=1");

    connect(proc, &QProcess::readyReadStandardOutput, this, [this, proc, sawFrame, fallbackFd]() {
        if (m_pipewireScreenProc != proc || !m_screenFrameCallback)
            return;
        m_mjpegStreamBuf.append(proc->readAllStandardOutput());
        const QByteArray frame = extractLatestJpegFrame(&m_mjpegStreamBuf, &m_mjpegScanOffset);
        if (!frame.isEmpty()) {
            if (!*sawFrame) {
                *sawFrame = true;
                if (fallbackFd)
                    fallbackFd->closeNow();
            }
            m_screenFrameCallback(frame, m_screenMonitor);
        }
    });

    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc, seq, useHardware, sawFrame, fallbackFd, nodeId, srcWidth, srcHeight](int, QProcess::ExitStatus) {
                if (m_pipewireScreenProc == proc)
                    m_pipewireScreenProc = nullptr;
                proc->deleteLater();
                if (seq == m_screenStreamSeq && m_pipewireStreamActive) {
                    if (useHardware && !*sawFrame && fallbackFd && fallbackFd->fd >= 0) {
                        const int retryFd = fallbackFd->fd;
                        launchPipeWireMjpegPipeline(seq, retryFd, nodeId, srcWidth, srcHeight, false);
                        fallbackFd->closeNow();
                        return;
                    }
                    startGrimScreenLoop();
                }
            });

    if (useHardware) {
        auto *watchdog = new QTimer(proc);
        watchdog->setSingleShot(true);
        watchdog->setInterval(2500);
        connect(watchdog, &QTimer::timeout, this, [this, proc, sawFrame]() {
            if (m_pipewireScreenProc == proc && !*sawFrame && proc->state() != QProcess::NotRunning)
                proc->kill();
        });
        connect(proc, &QProcess::started, watchdog, qOverload<>(&QTimer::start));
    }

    proc->start(m_gstPath, args);
    ::close(childFd);
}

void DesktopBridge::stopLiveScreen() {
    ++m_screenStreamSeq;
    const bool wasActive = m_screenTimer.isActive() || m_pipewireStreamActive;
    m_screenTimer.stop();
    m_pipewireStreamActive = false;
    m_liveScreenFlag.store(false);
    m_mjpegStreamBuf.clear();
    m_mjpegScanOffset = 0;
    stopOwnedProcess(m_screenProc, this, false, 0);
    stopOwnedProcess(m_pipewireScreenProc, this, false, 400);
    if (!m_screenCastSessionPath.isEmpty()) {
        QDBusMessage closeMsg = QDBusMessage::createMethodCall(
            QStringLiteral("org.freedesktop.portal.Desktop"),
            m_screenCastSessionPath,
            QStringLiteral("org.freedesktop.portal.Session"),
            QStringLiteral("Close"));
        QDBusConnection::sessionBus().asyncCall(closeMsg);
        m_screenCastSessionPath.clear();
    }
    m_screenCaptureBusy = false;
    m_screenFrameCallback = nullptr;
    if (wasActive)
        emit liveScreenChanged();
}

bool DesktopBridge::startVirtualWebcam() {
    if (m_webcamProc)
        return true;
    refreshTools();
    if (m_gstPath.isEmpty()) {
        emit statusMessage(tr("gst-launch-1.0 is required for PipeWire virtual webcam"), true);
        return false;
    }

    auto *proc = new QProcess(this);
    m_webcamProc = proc;
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
                if (m_webcamProc == proc) {
                    m_webcamProc = nullptr;
                    emit webcamChanged();
                }
                proc->deleteLater();
            });
    const QStringList args = {
        QStringLiteral("-q"),
        QStringLiteral("fdsrc"),
        QStringLiteral("!"), QStringLiteral("rawvideoparse"),
        QStringLiteral("use-sink-caps=false"),
        QStringLiteral("width=640"), QStringLiteral("height=480"),
        QStringLiteral("format=rgb"), QStringLiteral("framerate=15/1"),
        QStringLiteral("!"), QStringLiteral("videoconvert"),
        QStringLiteral("!"), QStringLiteral("pipewiresink"),
        QStringLiteral("sync=false"),
        QStringLiteral("stream-properties=properties,media.class=Video/Source,media.role=Camera,node.name=omalexy_webcam,node.description=Omalexy-Webcam"),
    };
    proc->start(m_gstPath, args);
    if (!proc->waitForStarted(1500)) {
        m_webcamProc = nullptr;
        proc->deleteLater();
        emit statusMessage(tr("Failed to start PipeWire virtual webcam"), true);
        return false;
    }
    emit webcamChanged();
    emit statusMessage(tr("Virtual webcam 'Omalexy-Webcam' active in PipeWire (no USB needed)"), false);
    return true;
}

void DesktopBridge::stopVirtualWebcam() {
    if (!m_webcamProc)
        return;
    stopOwnedProcess(m_webcamProc, this, false, 0);
    emit webcamChanged();
}

void DesktopBridge::feedVirtualWebcamFrame(const QByteArray &jpegBytes) {
    if (!m_webcamProc || m_webcamProc->state() != QProcess::Running)
        return;
    if (m_webcamProc->bytesToWrite() > 640 * 480 * 3 * 2)
        return;
    const QImage img = QImage::fromData(jpegBytes, "JPEG");
    if (!img.isNull())
        feedVirtualWebcamFrame(img);
}

void DesktopBridge::feedVirtualWebcamFrame(const QImage &img) {
    if (img.isNull() || !m_webcamProc || m_webcamProc->state() != QProcess::Running)
        return;
    if (m_webcamProc->bytesToWrite() > 640 * 480 * 3 * 2)
        return;

    if (img.size() == QSize(640, 480) && img.format() == QImage::Format_RGB888 && img.bytesPerLine() == 640 * 3) {
        m_webcamProc->write(reinterpret_cast<const char *>(img.constBits()),
                            static_cast<qint64>(640) * 480 * 3);
        return;
    }

    const QImage scaled = (img.size() == QSize(640, 480)
                               ? img
                               : img.scaled(640, 480, Qt::KeepAspectRatio, Qt::FastTransformation))
                              .convertToFormat(QImage::Format_RGB888);
    if (scaled.size() == QSize(640, 480) && scaled.bytesPerLine() == 640 * 3) {
        m_webcamProc->write(reinterpret_cast<const char *>(scaled.constBits()),
                            static_cast<qint64>(640) * 480 * 3);
        return;
    }
    QImage canvas(640, 480, QImage::Format_RGB888);
    canvas.fill(Qt::black);
    const int ox = (640 - scaled.width()) / 2;
    const int oy = (480 - scaled.height()) / 2;
    for (int y = 0; y < scaled.height(); ++y) {
        std::memcpy(canvas.scanLine(oy + y) + ox * 3,
                    scaled.constScanLine(y),
                    static_cast<size_t>(scaled.width() * 3));
    }
    m_webcamProc->write(reinterpret_cast<const char *>(canvas.constBits()),
                        static_cast<qint64>(640) * 480 * 3);
}

bool DesktopBridge::startWifiPhoneMic(int sampleRate, int channels) {
    if (m_wifiMicProc)
        return true;
    refreshTools();
    if (m_pwCatPath.isEmpty()) {
        emit statusMessage(tr("pw-cat is required for PipeWire Wi-Fi microphone"), true);
        return false;
    }

    const int rate = qBound(16000, sampleRate, 48000);
    const int ch = qBound(1, channels, 2);
    auto *proc = new QProcess(this);
    m_wifiMicProc = proc;
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
                if (m_wifiMicProc == proc) {
                    m_wifiMicProc = nullptr;
                    emit wifiMicChanged();
                }
                proc->deleteLater();
            });

    const QStringList args = {
        QStringLiteral("-p"),
        QStringLiteral("-a"),
        QStringLiteral("--rate"), QString::number(rate),
        QStringLiteral("--channels"), QString::number(ch),
        QStringLiteral("--format"), QStringLiteral("s16"),
        QStringLiteral("--latency"), QStringLiteral("20ms"),
        QStringLiteral("--target"), QStringLiteral("0"),
        QStringLiteral("-P"),
        QStringLiteral("{ media.class = Audio/Source node.name = omalexy_phone_mic node.description = \"Omalexy Phone Mic\" }"),
        QStringLiteral("-"),
    };
    proc->start(m_pwCatPath, args);
    if (!proc->waitForStarted(1500)) {
        m_wifiMicProc = nullptr;
        proc->deleteLater();
        emit statusMessage(tr("Failed to start PipeWire Wi-Fi microphone"), true);
        return false;
    }
    emit wifiMicChanged();
    emit statusMessage(tr("PipeWire mic 'Omalexy Phone Mic' active over Wi-Fi"), false);
    return true;
}

void DesktopBridge::stopWifiPhoneMic() {
    if (!m_wifiMicProc)
        return;
    stopOwnedProcess(m_wifiMicProc, this, false, 0);
    emit wifiMicChanged();
}

void DesktopBridge::feedWifiPhoneMicPcm(const QByteArray &pcmBytes) {
    if (!m_wifiMicProc || m_wifiMicProc->state() != QProcess::Running || pcmBytes.isEmpty())
        return;
    if (m_wifiMicProc->bytesToWrite() > 96000)
        return;
    m_wifiMicProc->write(pcmBytes);
}

bool DesktopBridge::startLaptopAudioForward(std::function<void(const QByteArray &pcmBytes)> onPcm) {
    if (m_wifiSpeakerProc)
        return true;
    refreshTools();
    if (m_pwCatPath.isEmpty()) {
        emit statusMessage(tr("pw-cat is required for laptop audio streaming"), true);
        return false;
    }
    m_audioForwardCallback = std::move(onPcm);
    auto *proc = new QProcess(this);
    m_wifiSpeakerProc = proc;
    connect(proc, &QProcess::readyReadStandardOutput, this, [this, proc]() {
        const QByteArray pcm = proc->readAllStandardOutput();
        if (!pcm.isEmpty() && m_audioForwardCallback)
            m_audioForwardCallback(pcm);
    });
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
                if (m_wifiSpeakerProc == proc) {
                    m_wifiSpeakerProc = nullptr;
                    m_audioForwardCallback = nullptr;
                    emit wifiSpeakerChanged();
                }
                proc->deleteLater();
            });

    const QStringList args = {
        QStringLiteral("-r"),
        QStringLiteral("-a"),
        QStringLiteral("--rate"), QString::number(48000),
        QStringLiteral("--channels"), QString::number(2),
        QStringLiteral("--format"), QStringLiteral("s16"),
        QStringLiteral("--latency"), QStringLiteral("20ms"),
        QStringLiteral("-P"),
        QStringLiteral("{ stream.capture.sink = true node.name = omalexy_audio_tap }"),
        QStringLiteral("-"),
    };
    proc->start(m_pwCatPath, args);
    if (!proc->waitForStarted(1500)) {
        m_wifiSpeakerProc = nullptr;
        m_audioForwardCallback = nullptr;
        proc->deleteLater();
        return false;
    }
    emit wifiSpeakerChanged();
    return true;
}

void DesktopBridge::stopLaptopAudioForward() {
    if (!m_wifiSpeakerProc)
        return;
    m_audioForwardCallback = nullptr;
    stopOwnedProcess(m_wifiSpeakerProc, this, false, 0);
    emit wifiSpeakerChanged();
}

bool DesktopBridge::startSidecar(int width, int height, double scale) {
    if (m_sidecarActive)
        return true;
    const QString hyprctl = QStandardPaths::findExecutable(QStringLiteral("hyprctl"));
    if (hyprctl.isEmpty()) {
        emit statusMessage(tr("Hyprland is required for Sidecar display"), true);
        return false;
    }
    const int w = qBound(800, width, 3840);
    const int h = qBound(600, height, 2400);
    const double s = qBound(0.5, scale, 3.0);
    const QString outputName = QStringLiteral("OmalexySidecar");

    auto runSocketOrCtl = [](const QByteArray &sockCmd, const QStringList &ctlArgs, int timeoutMs) {
        QByteArray sockReply;
        if (queryHyprlandSocket(sockCmd, &sockReply, timeoutMs)) {
            const QString reply = QString::fromUtf8(sockReply).trimmed();
            return !reply.contains(QLatin1String("error"), Qt::CaseInsensitive)
                && !reply.contains(QLatin1String("unknown"), Qt::CaseInsensitive);
        }
        const QString hyprctl = cachedExecutable(QStringLiteral("hyprctl"));
        if (hyprctl.isEmpty())
            return false;
        QProcess p;
        p.start(hyprctl, ctlArgs);
        return p.waitForFinished(timeoutMs) && p.exitCode() == 0;
    };

    if (!runSocketOrCtl(QStringLiteral("output create headless %1").arg(outputName).toUtf8(),
                        {QStringLiteral("output"), QStringLiteral("create"), QStringLiteral("headless"), outputName},
                        1200)) {
        emit statusMessage(tr("Failed to create Hyprland Sidecar virtual display"), true);
        return false;
    }

    const QString monSpec = QStringLiteral("%1,%2x%3@60,auto,%4").arg(outputName).arg(w).arg(h).arg(s, 0, 'f', 2);
    runSocketOrCtl(QStringLiteral("keyword monitor %1").arg(monSpec).toUtf8(),
                   {QStringLiteral("keyword"), QStringLiteral("monitor"), monSpec},
                   800);

    m_sidecarActive = true;
    m_sidecarOutput = outputName;
    emit sidecarChanged();
    emit statusMessage(tr("Sidecar display '%1' created (%2x%3)").arg(outputName).arg(w).arg(h), false);
    return true;
}

void DesktopBridge::stopSidecar() {
    if (!m_sidecarActive && m_sidecarOutput.isEmpty())
        return;
    const QString out = m_sidecarOutput.isEmpty() ? QStringLiteral("OmalexySidecar") : m_sidecarOutput;
    QByteArray sockReply;
    if (!queryHyprlandSocket(QStringLiteral("output remove %1").arg(out).toUtf8(), &sockReply, 1000)) {
        if (const QString hyprctl = cachedExecutable(QStringLiteral("hyprctl")); !hyprctl.isEmpty()) {
            QProcess p;
            p.start(hyprctl, {QStringLiteral("output"), QStringLiteral("remove"), out});
            p.waitForFinished(1000);
        }
    }
    m_sidecarActive = false;
    m_sidecarOutput.clear();
    emit sidecarChanged();
}

void DesktopBridge::captureNextScreenFrame() {
    if (m_screenCaptureBusy || m_grimPath.isEmpty() || !m_screenFrameCallback)
        return;

    m_screenCaptureBusy = true;
    QStringList args;
    args << "-c";
    if (!m_screenMonitor.isEmpty())
        args << "-o" << m_screenMonitor;
    args << "-s" << QString::number(m_screenScale, 'f', 2)
         << "-t" << "jpeg"
         << "-q" << QString::number(m_screenQuality)
         << "-";

    auto *proc = new QProcess(this);
    m_screenProc = proc;
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int code, QProcess::ExitStatus status) {
                const QByteArray jpeg = proc->readAllStandardOutput();
                if (m_screenProc == proc)
                    m_screenProc = nullptr;
                proc->deleteLater();
                m_screenCaptureBusy = false;

                if (status == QProcess::NormalExit && code == 0 && !jpeg.isEmpty() && m_screenFrameCallback)
                    m_screenFrameCallback(jpeg, m_screenMonitor);
            });
    proc->start(m_grimPath, args);
}

QByteArray DesktopBridge::stripJsoncCommentsAndTrailingCommas(const QByteArray &raw) {
    QByteArray noComments;
    noComments.reserve(raw.size());
    bool inString = false;
    bool escaped = false;

    for (int i = 0; i < raw.size(); ++i) {
        const char ch = raw[i];
        if (inString) {
            noComments.append(ch);
            if (escaped) {
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '"') {
                inString = false;
            }
            continue;
        }
        if (ch == '"') {
            inString = true;
            noComments.append(ch);
            continue;
        }
        if (ch == '/' && i + 1 < raw.size() && raw[i + 1] == '/') {
            while (i < raw.size() && raw[i] != '\n')
                ++i;
            if (i < raw.size())
                noComments.append('\n');
            continue;
        }
        noComments.append(ch);
    }

    QByteArray out;
    out.reserve(noComments.size());
    inString = false;
    escaped = false;
    for (int i = 0; i < noComments.size(); ++i) {
        const char ch = noComments[i];
        if (inString) {
            out.append(ch);
            if (escaped) {
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '"') {
                inString = false;
            }
            continue;
        }
        if (ch == '"') {
            inString = true;
            out.append(ch);
            continue;
        }
        if (ch == ',') {
            int j = i + 1;
            while (j < noComments.size() && (noComments[j] == ' ' || noComments[j] == '\t'
                                             || noComments[j] == '\r' || noComments[j] == '\n')) {
                ++j;
            }
            if (j < noComments.size() && (noComments[j] == '}' || noComments[j] == ']'))
                continue;
        }
        out.append(ch);
    }
    return out;
}

QList<DesktopBridge::OmarchyMenuItem> DesktopBridge::buildOmarchyMenuItems(
    const std::shared_ptr<OmarchyMenuCache> &cache) {
    QList<OmarchyMenuItem> items;
    QHash<QString, int> indexById;

    const QStringList paths = {
        QStringLiteral("/usr/share/omarchy/default/omarchy/omarchy-menu.jsonc"),
        QDir::homePath() + QStringLiteral("/.config/omarchy/extensions/omarchy-menu.jsonc"),
    };

    for (const QString &path : paths) {
        QFile f(path);
        if (!f.open(QIODevice::ReadOnly))
            continue;
        const QByteArray clean = stripJsoncCommentsAndTrailingCommas(f.readAll());
        const QJsonDocument doc = QJsonDocument::fromJson(clean);
        if (!doc.isObject())
            continue;
        QJsonObject rootObj = doc.object();
        if (rootObj.value("items").isObject())
            rootObj = rootObj.value("items").toObject();

        for (auto it = rootObj.begin(); it != rootObj.end(); ++it) {
            if (!it.value().isObject())
                continue;
            const QString id = it.key();
            const QJsonObject obj = it.value().toObject();
            OmarchyMenuItem entry;
            entry.id = id;
            if (obj.contains("parent")) {
                entry.parent = obj.value("parent").toString();
            } else if (id.contains('.')) {
                entry.parent = id.left(id.lastIndexOf('.'));
            } else {
                entry.parent = QStringLiteral("root");
            }
            entry.label = obj.value("label").toString(id);
            entry.description = obj.value("description").toString();
            entry.action = obj.value("action").toString();
            entry.icon = obj.value("icon").toString();
            entry.checkedCmd = obj.value("checked").toString();
            entry.kind = !entry.action.isEmpty() ? QStringLiteral("action") : QStringLiteral("menu");

            if (indexById.contains(id)) {
                entry.order = items[indexById.value(id)].order;
                items[indexById.value(id)] = entry;
            } else {
                entry.order = static_cast<int>(items.size());
                indexById.insert(id, items.size());
                items.append(entry);
            }
        }
    }

    // Dynamically populate installed Omarchy themes under appearance.theme.
    if (const QString themeListBin = QStandardPaths::findExecutable("omarchy-theme-list"); !themeListBin.isEmpty()) {
        QString currentTheme;
        if (const QString curBin = QStandardPaths::findExecutable("omarchy-theme-current"); !curBin.isEmpty()) {
            QProcess curProc;
            curProc.start(curBin, {});
            if (curProc.waitForFinished(250))
                currentTheme = QString::fromUtf8(curProc.readAllStandardOutput()).trimmed();
        }

        QProcess listProc;
        listProc.start(themeListBin, {});
        if (listProc.waitForFinished(350)) {
            const QStringList themes = QString::fromUtf8(listProc.readAllStandardOutput())
                .split('\n', Qt::SkipEmptyParts);
            for (const QString &t : themes) {
                const QString name = t.trimmed();
                if (name.isEmpty())
                    continue;
                QString slug = name.toLower();
                slug.replace(' ', '-');
                OmarchyMenuItem themeItem;
                themeItem.id = QStringLiteral("appearance.theme.%1").arg(slug);
                themeItem.parent = QStringLiteral("appearance.theme");
                themeItem.kind = QStringLiteral("action");
                themeItem.label = (name == currentTheme) ? QStringLiteral("%1 (Active)").arg(name) : name;
                themeItem.description = QStringLiteral("Switch Omarchy desktop & phone theme");
                QString escaped = name;
                escaped.replace('\'', "'\\''");
                themeItem.action = QStringLiteral("omarchy-theme-set '%1'").arg(escaped);
                themeItem.order = static_cast<int>(items.size());
                items.append(themeItem);
            }
        }
    }

    // Scan .desktop files on a longer TTL so theme refreshes avoid disk thrashing.
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    QList<OmarchyMenuItem> desktopItems;
    bool needDesktopScan = false;
    {
        QMutexLocker locker(&cache->mutex);
        if (cache->desktopCacheMs > 0 && now - cache->desktopCacheMs < 300000) {
            desktopItems = cache->desktopItems;
        } else {
            needDesktopScan = true;
        }
    }
    if (needDesktopScan) {
        struct DesktopAppEntry {
            QString desktopId;
            QString name;
            QString comment;
        };
        QList<DesktopAppEntry> appEntries;
        QSet<QString> seenDesktopIds;
        const QStringList appDirs = {
            QDir::homePath() + QStringLiteral("/.local/share/applications"),
            QStringLiteral("/usr/local/share/applications"),
            QStringLiteral("/usr/share/applications"),
        };
        for (const QString &dirPath : appDirs) {
            const QFileInfoList files = QDir(dirPath).entryInfoList({"*.desktop"}, QDir::Files);
            for (const QFileInfo &fi : files) {
                const QString desktopId = fi.fileName();
                if (seenDesktopIds.contains(desktopId))
                    continue;
                seenDesktopIds.insert(desktopId);

                QFile f(fi.filePath());
                if (!f.open(QIODevice::ReadOnly))
                    continue;

                bool inDesktopEntry = false;
                bool hidden = false;
                bool isApp = false;
                QString name;
                QString comment;
                QString execLine;
                while (!f.atEnd()) {
                    const QString line = QString::fromUtf8(f.readLine()).trimmed();
                    if (line.startsWith('[')) {
                        inDesktopEntry = (line == QLatin1String("[Desktop Entry]"));
                        continue;
                    }
                    if (!inDesktopEntry || line.isEmpty() || line.startsWith('#'))
                        continue;
                    if (line == QLatin1String("NoDisplay=true") || line == QLatin1String("Hidden=true")) {
                        hidden = true;
                        break;
                    }
                    if (line == QLatin1String("Type=Application"))
                        isApp = true;
                    else if (line.startsWith("Name=") && name.isEmpty())
                        name = line.mid(5).trimmed();
                    else if (line.startsWith("Comment=") && comment.isEmpty())
                        comment = line.mid(8).trimmed();
                    else if (line.startsWith("Exec=") && execLine.isEmpty())
                        execLine = line.mid(5).trimmed();
                }
                if (hidden || !isApp || name.isEmpty() || execLine.isEmpty())
                    continue;
                appEntries.append(DesktopAppEntry{desktopId, name, comment});
            }
        }
        std::sort(appEntries.begin(), appEntries.end(), [](const DesktopAppEntry &a, const DesktopAppEntry &b) {
            return a.name.compare(b.name, Qt::CaseInsensitive) < 0;
        });
        for (const DesktopAppEntry &app : appEntries) {
            QString slug = app.desktopId;
            slug.replace('.', '_');
            QString escapedId = app.desktopId;
            escapedId.replace('\'', "'\\''");
            OmarchyMenuItem appItem;
            appItem.id = QStringLiteral("apps.%1").arg(slug);
            appItem.parent = QStringLiteral("apps");
            appItem.kind = QStringLiteral("action");
            appItem.label = app.name;
            appItem.description = app.comment.isEmpty() ? QStringLiteral("Launch application on laptop") : app.comment;
            appItem.action = QStringLiteral("setsid gtk-launch '%1' >/dev/null 2>&1 &").arg(escapedId);
            desktopItems.append(appItem);
        }
    }

    const int baseOrder = static_cast<int>(items.size());
    for (int i = 0; i < desktopItems.size(); ++i) {
        OmarchyMenuItem appItem = desktopItems[i];
        appItem.order = baseOrder + i;
        items.append(appItem);
    }

    {
        QMutexLocker locker(&cache->mutex);
        if (needDesktopScan) {
            cache->desktopItems = desktopItems;
            cache->desktopCacheMs = now;
        }
        cache->mergedItems = items;
        cache->menuCacheMs = now;
    }
    return items;
}

void DesktopBridge::scheduleOmarchyMenuRefresh() const {
    auto cache = m_omarchyMenuState;
    bool expected = false;
    if (!cache->refreshing.compare_exchange_strong(expected, true))
        return;
    QThreadPool::globalInstance()->start([cache]() {
        buildOmarchyMenuItems(cache);
        cache->refreshing.store(false);
    });
}

QList<DesktopBridge::OmarchyMenuItem> DesktopBridge::parseOmarchyMenu() const {
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    QList<OmarchyMenuItem> snapshot;
    qint64 cachedAt = 0;
    {
        QMutexLocker locker(&m_omarchyMenuState->mutex);
        snapshot = m_omarchyMenuState->mergedItems;
        cachedAt = m_omarchyMenuState->menuCacheMs;
    }
    if (cachedAt > 0 && now - cachedAt < 30000)
        return snapshot;

    // On a cold cache (rare race before constructor warm-up finishes), populate
    // once synchronously so callers never see a bogus empty menu; refresh async thereafter.
    if (cachedAt == 0)
        return buildOmarchyMenuItems(m_omarchyMenuState);

    scheduleOmarchyMenuRefresh();
    return snapshot;
}

QVariantList DesktopBridge::omarchyMenuItems(const QString &parentId, const QString &searchQuery) {
    const QList<OmarchyMenuItem> all = parseOmarchyMenu();
    QSet<QString> hasChildrenSet;
    for (const OmarchyMenuItem &it : all) {
        if (!it.parent.isEmpty())
            hasChildrenSet.insert(it.parent);
    }

    const QString query = searchQuery.trimmed().toLower();
    const QString targetParent = parentId.isEmpty() ? QStringLiteral("root") : parentId;

    QVariantList result;
    for (const OmarchyMenuItem &it : all) {
        const bool isSubmenu = hasChildrenSet.contains(it.id) || it.kind == QLatin1String("menu");
        if (!query.isEmpty()) {
            const bool matches = it.label.toLower().contains(query)
                || it.description.toLower().contains(query)
                || it.id.toLower().contains(query);
            if (!matches)
                continue;
        } else if (it.parent != targetParent) {
            continue;
        }
        // Skip empty submenus that rely on shell-only providers we don't list statically.
        if (it.action.isEmpty() && !hasChildrenSet.contains(it.id))
            continue;

        const bool treatAsMenu = (isSubmenu && it.action.isEmpty())
            || (it.id == QLatin1String("apps") && hasChildrenSet.contains(it.id));

        result.append(QVariantMap{
            {"id", it.id},
            {"parent", it.parent},
            {"kind", treatAsMenu ? QStringLiteral("menu") : it.kind},
            {"hasChildren", hasChildrenSet.contains(it.id)},
            {"label", it.label},
            {"description", it.description},
        });
    }
    return result;
}

bool DesktopBridge::resolveOmarchyMenuAction(const QString &itemId, QString *labelOut, QString *terminalCmdOut, QString *errorOut) {
    const QList<OmarchyMenuItem> all = parseOmarchyMenu();
    for (const OmarchyMenuItem &it : all) {
        if (it.id != itemId)
            continue;
        if (it.action.isEmpty()) {
            if (errorOut)
                *errorOut = QStringLiteral("Menu item has no action");
            return false;
        }
        if (labelOut)
            *labelOut = it.label;

        const QString act = it.action.trimmed();
        QString inner;
        const QString presPrefix = QStringLiteral("omarchy-launch-floating-terminal-with-presentation ");
        const QString xdgTermRe = QStringLiteral("^xdg-terminal-exec\\s+(?:--[^\\s]+\\s+)*(.+)$");
        if (act.startsWith(presPrefix)) {
            inner = act.mid(presPrefix.size()).trimmed();
            if (inner.size() >= 2 && ((inner.startsWith('\'') && inner.endsWith('\''))
                                      || (inner.startsWith('"') && inner.endsWith('"')))) {
                inner = inner.mid(1, inner.size() - 2);
            }
        } else if (const auto m = QRegularExpression(xdgTermRe).match(act); m.hasMatch()) {
            inner = m.captured(1).trimmed();
        } else if (itemId.startsWith("install.") || itemId.startsWith("remove.") || itemId.startsWith("update")) {
            if (!act.contains("omarchy-theme-bg") && !act.contains("omarchy-webapp-")
                && !act.contains("omarchy-tui-") && !act.contains("omarchy-theme-remove")
                && !act.contains("omarchy-icons-remove")) {
                inner = act;
            }
        }

        if (terminalCmdOut)
            *terminalCmdOut = inner;
        return true;
    }
    if (errorOut)
        *errorOut = QStringLiteral("Unknown Omarchy menu item");
    return false;
}

bool DesktopBridge::execOmarchyMenuItem(const QString &itemId, QString *labelOut, QString *errorOut) {
    const QList<OmarchyMenuItem> all = parseOmarchyMenu();
    for (const OmarchyMenuItem &it : all) {
        if (it.id == itemId) {
            if (it.action.isEmpty()) {
                if (errorOut)
                    *errorOut = QStringLiteral("Menu item has no action");
                return false;
            }
            if (!QProcess::startDetached("/bin/sh", {"-c", it.action})) {
                if (errorOut)
                    *errorOut = QStringLiteral("Failed to execute Omarchy action");
                return false;
            }
            if (labelOut)
                *labelOut = it.label;
            emit statusMessage(tr("Omarchy Menu: %1").arg(it.label), false);
            return true;
        }
    }
    if (errorOut)
        *errorOut = QStringLiteral("Unknown Omarchy menu item");
    return false;
}

bool DesktopBridge::triggerOmarchyMenuOnLaptop(const QString &verb, const QString &route) {
    refreshTools();
    if (m_omarchyMenuPath.isEmpty())
        return false;
    const QString cleanVerb = (verb == QLatin1String("summon") || verb == QLatin1String("close"))
        ? verb
        : QStringLiteral("toggle");
    const QString cleanRoute = route.trimmed().isEmpty() ? QStringLiteral("root") : route.trimmed();
    static const QRegularExpression kRouteRe(QStringLiteral("^[A-Za-z0-9._/-]{1,64}$"));
    if (!kRouteRe.match(cleanRoute).hasMatch() || cleanRoute.startsWith(QLatin1Char('-'))
        || cleanRoute.contains(QLatin1String(".."))) {
        return false;
    }
    QStringList args{cleanVerb};
    if (cleanVerb != QLatin1String("close"))
        args << cleanRoute;
    return QProcess::startDetached(m_omarchyMenuPath, args);
}

void DesktopBridge::loadCustomCommands() {
    QDir(m_configDir).mkpath(".");
    const QString path = QDir(m_configDir).filePath("commands.json");
    QFile f(path);
    if (f.open(QIODevice::ReadOnly)) {
        const QJsonArray arr = QJsonDocument::fromJson(f.readAll()).array();
        m_customCommands.clear();
        for (const QJsonValue &v : arr)
            m_customCommands.append(v.toObject().toVariantMap());
    } else {
        m_customCommands = {
            QVariantMap{{"id", "term"}, {"label", tr("Open Terminal")}, {"command", "uwsm app -- xdg-terminal-exec"}},
            QVariantMap{{"id", "night"}, {"label", tr("Toggle Night Light")}, {"command", "omarchy-toggle-nightlight"}},
            QVariantMap{{"id", "files"}, {"label", tr("Open Downloads")}, {"command", "xdg-open ~/Downloads/Omalexy"}},
        };
        saveCustomCommands();
    }
    emit customCommandsChanged();
}

void DesktopBridge::saveCustomCommands() {
    QDir(m_configDir).mkpath(".");
    QJsonArray arr;
    for (const QVariant &v : m_customCommands)
        arr.append(QJsonObject::fromVariantMap(v.toMap()));
    QSaveFile f(QDir(m_configDir).filePath("commands.json"));
    f.setDirectWriteFallback(false);
    if (f.open(QIODevice::WriteOnly)) {
        f.write(QJsonDocument(arr).toJson(QJsonDocument::Indented));
        f.commit();
    }
}

void DesktopBridge::addCustomCommand(const QString &label, const QString &command) {
    if (label.trimmed().isEmpty() || command.trimmed().isEmpty())
        return;
    m_customCommands.append(QVariantMap{
        {"id", QUuid::createUuid().toString(QUuid::WithoutBraces).left(8)},
        {"label", label.trimmed()},
        {"command", command.trimmed()},
    });
    saveCustomCommands();
    emit customCommandsChanged();
}

void DesktopBridge::removeCustomCommand(const QString &id) {
    for (int i = 0; i < m_customCommands.size(); ++i) {
        if (m_customCommands[i].toMap().value("id").toString() == id) {
            m_customCommands.removeAt(i);
            saveCustomCommands();
            emit customCommandsChanged();
            return;
        }
    }
}

bool DesktopBridge::runCustomCommand(const QString &id, QString *errorOut) {
    for (const QVariant &v : m_customCommands) {
        const QVariantMap map = v.toMap();
        if (map.value("id").toString() == id) {
            const QString cmd = map.value("command").toString();
            if (!QProcess::startDetached("/bin/sh", {"-c", cmd})) {
                if (errorOut)
                    *errorOut = QStringLiteral("Failed to launch command");
                return false;
            }
            emit statusMessage(tr("Ran command: %1").arg(map.value("label").toString()), false);
            return true;
        }
    }
    if (errorOut)
        *errorOut = QStringLiteral("Unknown command id");
    return false;
}

void DesktopBridge::refreshAdbDevices() {
    refreshTools();
    if (m_adbPath.isEmpty())
        return;

    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int code, QProcess::ExitStatus status) {
                const QString out = QString::fromUtf8(proc->readAllStandardOutput());
                proc->deleteLater();
                QVariantList devices;
                if (status == QProcess::NormalExit && code == 0) {
                    const QStringList lines = out.split('\n', Qt::SkipEmptyParts);
                    for (const QString &line : lines) {
                        if (line.startsWith("List of devices"))
                            continue;
                        const QStringList cols = line.split(QRegularExpression("\\s+"), Qt::SkipEmptyParts);
                        if (cols.size() >= 2) {
                            QString model;
                            for (const QString &c : cols) {
                                if (c.startsWith("model:"))
                                    model = c.mid(6);
                            }
                            devices.append(QVariantMap{
                                {"serial", cols[0]},
                                {"state", cols[1]},
                                {"model", model.isEmpty() ? cols[0] : model},
                            });
                        }
                    }
                }
                m_adbDevices = devices;
                m_adbStatus = devices.isEmpty()
                    ? tr("No ADB devices connected")
                    : tr("%Ln ADB device(s) ready", "", static_cast<int>(devices.size()));
                emit adbChanged();
            });
    proc->start(m_adbPath, {"devices", "-l"});
}

void DesktopBridge::runAdb(const QStringList &args, const QString &successMsg) {
    refreshTools();
    if (m_adbPath.isEmpty()) {
        emit statusMessage(tr("ADB is missing. Run: omarchy pkg add android-tools"), true);
        return;
    }
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc, successMsg](int code, QProcess::ExitStatus status) {
                const QString out = (proc->readAllStandardOutput() + proc->readAllStandardError()).trimmed();
                proc->deleteLater();
                if (status == QProcess::NormalExit && code == 0) {
                    emit statusMessage(successMsg.isEmpty() ? out : successMsg, false);
                } else {
                    emit statusMessage(out.isEmpty() ? tr("ADB command failed") : out, true);
                }
                refreshAdbDevices();
            });
    proc->start(m_adbPath, args);
}

void DesktopBridge::connectWirelessAdb(const QString &host, int port) {
    if (host.trimmed().isEmpty() || port <= 0)
        return;
    runAdb({"connect", QStringLiteral("%1:%2").arg(host.trimmed()).arg(port)},
           tr("Connected ADB to %1:%2").arg(host.trimmed()).arg(port));
}

void DesktopBridge::pairWirelessAdb(const QString &host, int port, const QString &pairingCode) {
    if (host.trimmed().isEmpty() || port <= 0 || pairingCode.trimmed().isEmpty())
        return;
    runAdb({"pair", QStringLiteral("%1:%2").arg(host.trimmed()).arg(port), pairingCode.trimmed()},
           tr("Paired Wireless ADB with %1:%2").arg(host.trimmed()).arg(port));
}

void DesktopBridge::enableTcpipAdb() {
    runAdb({"tcpip", "5555"}, tr("Switched USB ADB device to Wi-Fi port 5555"));
}

void DesktopBridge::installApkViaAdb(const QString &apkPath) {
    if (!QFileInfo::exists(apkPath)) {
        emit statusMessage(tr("APK not built yet: %1").arg(apkPath), true);
        return;
    }
    runAdb({"install", "-r", apkPath}, tr("Installed Omalexy on connected Android device via ADB"));
}

void DesktopBridge::launchScrcpyScreen(bool turnScreenOff, bool stayAwake) {
    refreshTools();
    if (m_scrcpyPath.isEmpty()) {
        emit statusMessage(tr("scrcpy is not installed. Run: omarchy pkg add scrcpy"), true);
        return;
    }
    stopScrcpy();
    QStringList args = {"--window-title", "Omalexy · Phone Screen"};
    if (turnScreenOff)
        args << "--turn-screen-off";
    if (stayAwake)
        args << "--stay-awake";
    m_scrcpyProcess = new QProcess(this);
    if (!m_adbPath.isEmpty()) {
        QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
        env.insert("ADB", m_adbPath);
        m_scrcpyProcess->setProcessEnvironment(env);
    }
    connect(m_scrcpyProcess, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this](int code, QProcess::ExitStatus) {
                const QString err = QString::fromUtf8(m_scrcpyProcess->readAllStandardError()).trimmed();
                m_scrcpyProcess->deleteLater();
                m_scrcpyProcess = nullptr;
                emit scrcpyRunningChanged();
                if (code != 0 && !err.isEmpty())
                    emit statusMessage(err, true);
            });
    m_scrcpyProcess->start(m_scrcpyPath, args);
    emit scrcpyRunningChanged();
}

void DesktopBridge::launchScrcpyCamera(const QString &facing) {
    refreshTools();
    if (m_scrcpyPath.isEmpty()) {
        emit statusMessage(tr("scrcpy is not installed. Run: omarchy pkg add scrcpy"), true);
        return;
    }
    stopScrcpy();
    QStringList args = {
        "--video-source=camera",
        QStringLiteral("--camera-facing=%1").arg(facing == QLatin1String("front") ? "front" : "back"),
        "--window-title", "Omalexy · Phone Camera"
    };
    m_scrcpyProcess = new QProcess(this);
    if (!m_adbPath.isEmpty()) {
        QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
        env.insert("ADB", m_adbPath);
        m_scrcpyProcess->setProcessEnvironment(env);
    }
    connect(m_scrcpyProcess, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this](int code, QProcess::ExitStatus) {
                const QString err = QString::fromUtf8(m_scrcpyProcess->readAllStandardError()).trimmed();
                m_scrcpyProcess->deleteLater();
                m_scrcpyProcess = nullptr;
                emit scrcpyRunningChanged();
                if (code != 0 && !err.isEmpty())
                    emit statusMessage(err, true);
            });
    m_scrcpyProcess->start(m_scrcpyPath, args);
    emit scrcpyRunningChanged();
}

void DesktopBridge::stopScrcpy() {
    if (!m_scrcpyProcess)
        return;
    stopOwnedProcess(m_scrcpyProcess, this, true, 1000);
    emit scrcpyRunningChanged();
}

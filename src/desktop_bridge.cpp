#include "desktop_bridge.h"

#include <QClipboard>
#include <QCoreApplication>
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusMessage>
#include <QDesktopServices>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QGuiApplication>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRegularExpression>
#include <QSaveFile>
#include <QStandardPaths>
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

} // namespace

DesktopBridge::DesktopBridge(const QString &configDir, QObject *parent)
    : QObject(parent), m_configDir(configDir) {
    refreshTools();
    loadCustomCommands();

    if (QClipboard *cb = QGuiApplication::clipboard()) {
        m_lastClipboardText = cb->text();
        connect(cb, &QClipboard::dataChanged, this, &DesktopBridge::onClipboardChanged);
    }
}

DesktopBridge::~DesktopBridge() {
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

void DesktopBridge::refreshTools() {
    const QString nextAdb = findAdbBinary();
    const QString nextScrcpy = findScrcpyBinary();
    if (nextAdb != m_adbPath || nextScrcpy != m_scrcpyPath) {
        m_adbPath = nextAdb;
        m_scrcpyPath = nextScrcpy;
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

void DesktopBridge::onClipboardChanged() {
    if (!m_clipboardSyncEnabled)
        return;
    QClipboard *cb = QGuiApplication::clipboard();
    if (!cb)
        return;
    const QString text = cb->text();
    if (m_suppressNextClipboard) {
        m_suppressNextClipboard = false;
        return;
    }
    if (text.isEmpty() || text == m_lastClipboardText)
        return;
    m_lastClipboardText = text;
    emit clipboardChangedByUser(text);
}

void DesktopBridge::showDesktopNotification(const QString &appName, const QString &title, const QString &body) {
    const QString bin = QStandardPaths::findExecutable("notify-send");
    if (bin.isEmpty())
        return;
    const QString sender = appName.isEmpty() ? QStringLiteral("Omarlexy") : QStringLiteral("Omarlexy · %1").arg(appName);
    QProcess::startDetached(bin, {"-a", sender, title.isEmpty() ? sender : title, body});
}

void DesktopBridge::ringLaptop() {
    showDesktopNotification(QStringLiteral("Find My Laptop"),
                            tr("Find My Laptop"),
                            tr("Your Samsung S25 pinged this laptop."));

    const QString player = !QStandardPaths::findExecutable("pw-play").isEmpty()
        ? QStandardPaths::findExecutable("pw-play")
        : QStandardPaths::findExecutable("paplay");
    if (!player.isEmpty()) {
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
        QProcess::startDetached(player, {wavPath});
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

QVariantMap DesktopBridge::readSystemStats() {
    QVariantMap stats;

    // CPU usage from /proc/stat delta.
    QFile statFile("/proc/stat");
    if (statFile.open(QIODevice::ReadOnly)) {
        const QString line = QString::fromLatin1(statFile.readLine()).trimmed();
        const QStringList parts = line.split(QRegularExpression("\\s+"));
        if (parts.size() >= 5 && parts[0] == QLatin1String("cpu")) {
            quint64 total = 0;
            for (int i = 1; i < parts.size(); ++i)
                total += parts[i].toULongLong();
            const quint64 idle = parts[4].toULongLong() + (parts.size() > 5 ? parts[5].toULongLong() : 0);
            if (m_prevCpuTotal > 0 && total > m_prevCpuTotal) {
                const double dTotal = static_cast<double>(total - m_prevCpuTotal);
                const double dIdle = static_cast<double>(idle - m_prevCpuIdle);
                stats.insert("cpuPercent", qRound(100.0 * (dTotal - dIdle) / dTotal));
            } else {
                stats.insert("cpuPercent", 0);
            }
            m_prevCpuTotal = total;
            m_prevCpuIdle = idle;
        }
    }

    // Memory usage from /proc/meminfo.
    QFile memFile("/proc/meminfo");
    if (memFile.open(QIODevice::ReadOnly)) {
        quint64 totalKb = 0;
        quint64 availKb = 0;
        while (!memFile.atEnd()) {
            const QString line = QString::fromLatin1(memFile.readLine());
            if (line.startsWith("MemTotal:"))
                totalKb = line.split(QRegularExpression("\\s+")).value(1).toULongLong();
            else if (line.startsWith("MemAvailable:"))
                availKb = line.split(QRegularExpression("\\s+")).value(1).toULongLong();
        }
        if (totalKb > 0) {
            const quint64 usedKb = totalKb > availKb ? totalKb - availKb : 0;
            stats.insert("memUsedMb", static_cast<int>(usedKb / 1024));
            stats.insert("memTotalMb", static_cast<int>(totalKb / 1024));
            stats.insert("memPercent", qRound(100.0 * usedKb / totalKb));
        }
    }

    // Battery from /sys/class/power_supply/BAT*.
    QDir psDir("/sys/class/power_supply");
    for (const QString &entry : psDir.entryList({"BAT*"}, QDir::Dirs)) {
        QFile cap(psDir.filePath(entry + "/capacity"));
        QFile st(psDir.filePath(entry + "/status"));
        if (cap.open(QIODevice::ReadOnly))
            stats.insert("batteryPercent", QString::fromLatin1(cap.readAll()).trimmed().toInt());
        if (st.open(QIODevice::ReadOnly))
            stats.insert("batteryStatus", QString::fromLatin1(st.readAll()).trimmed());
        break;
    }

    // Volume via wpctl.
    if (const QString wpctl = QStandardPaths::findExecutable("wpctl"); !wpctl.isEmpty()) {
        QProcess p;
        p.start(wpctl, {"get-volume", "@DEFAULT_AUDIO_SINK@"});
        if (p.waitForFinished(400)) {
            const QString out = QString::fromUtf8(p.readAllStandardOutput()).trimmed();
            const QRegularExpression re("Volume:\\s+([0-9.]+)");
            if (const auto m = re.match(out); m.hasMatch())
                stats.insert("volumePercent", qRound(m.captured(1).toDouble() * 100.0));
            stats.insert("muted", out.contains("[MUTED]"));
        }
    }

    // Active Hyprland window & workspace.
    if (const QString hyprctl = QStandardPaths::findExecutable("hyprctl"); !hyprctl.isEmpty()) {
        QProcess p;
        p.start(hyprctl, {"activewindow", "-j"});
        if (p.waitForFinished(400)) {
            const QJsonObject obj = QJsonDocument::fromJson(p.readAllStandardOutput()).object();
            stats.insert("activeWindow", obj.value("title").toString());
            stats.insert("activeClass", obj.value("class").toString());
            stats.insert("workspaceId", obj.value("workspace").toObject().value("id").toInt());
        }
    }

    return stats;
}

void DesktopBridge::setVolume(int percent) {
    const QString wpctl = QStandardPaths::findExecutable("wpctl");
    if (wpctl.isEmpty())
        return;
    const int clamped = qBound(0, percent, 150);
    QProcess::startDetached(wpctl, {"set-volume", "@DEFAULT_AUDIO_SINK@", QStringLiteral("%1%").arg(clamped)});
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

void DesktopBridge::mediaAction(const QString &action) {
    QString method;
    if (action == QLatin1String("play_pause"))
        method = QStringLiteral("PlayPause");
    else if (action == QLatin1String("next"))
        method = QStringLiteral("Next");
    else if (action == QLatin1String("previous"))
        method = QStringLiteral("Previous");
    else if (action == QLatin1String("stop"))
        method = QStringLiteral("Stop");
    else
        return;

    QDBusConnection bus = QDBusConnection::sessionBus();
    const QStringList services = bus.interface()->registeredServiceNames().value();
    for (const QString &svc : services) {
        if (svc.startsWith("org.mpris.MediaPlayer2.")) {
            QDBusMessage msg = QDBusMessage::createMethodCall(
                svc, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", method);
            bus.asyncCall(msg);
        }
    }
}

void DesktopBridge::switchWorkspace(int workspaceId) {
    const QString hyprctl = QStandardPaths::findExecutable("hyprctl");
    if (hyprctl.isEmpty() || workspaceId < 1 || workspaceId > 20)
        return;
    QProcess::startDetached(hyprctl, {"dispatch", "workspace", QString::number(workspaceId)});
}

void DesktopBridge::lockScreen() {
    const QString hyprlock = QStandardPaths::findExecutable("hyprlock");
    if (!hyprlock.isEmpty()) {
        QProcess::startDetached(hyprlock, {});
        return;
    }
    const QString loginctl = QStandardPaths::findExecutable("loginctl");
    if (!loginctl.isEmpty())
        QProcess::startDetached(loginctl, {"lock-session"});
}

void DesktopBridge::captureScreenshot(std::function<void(bool, const QByteArray &, const QString &)> callback) {
    const QString grim = QStandardPaths::findExecutable("grim");
    if (grim.isEmpty()) {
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
    proc->start(grim, {"-t", "png", "-"});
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
            QVariantMap{{"id", "files"}, {"label", tr("Open Downloads")}, {"command", "xdg-open ~/Downloads/Omarlexy"}},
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
    runAdb({"install", "-r", apkPath}, tr("Installed Omarlexy on Samsung S25 via ADB"));
}

void DesktopBridge::launchScrcpyScreen(bool turnScreenOff, bool stayAwake) {
    refreshTools();
    if (m_scrcpyPath.isEmpty()) {
        emit statusMessage(tr("scrcpy is not installed. Run: omarchy pkg add scrcpy"), true);
        return;
    }
    stopScrcpy();
    QStringList args = {"--window-title", "Omarlexy · Samsung S25"};
    if (turnScreenOff)
        args << "--turn-screen-off";
    if (stayAwake)
        args << "--stay-awake";
    if (!m_adbPath.isEmpty()) {
        QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
        env.insert("ADB", m_adbPath);
        m_scrcpyProcess = new QProcess(this);
        m_scrcpyProcess->setProcessEnvironment(env);
    } else {
        m_scrcpyProcess = new QProcess(this);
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
        "--window-title", "Omarlexy · S25 Camera"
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
    m_scrcpyProcess->terminate();
    if (!m_scrcpyProcess->waitForFinished(1000))
        m_scrcpyProcess->kill();
    m_scrcpyProcess->deleteLater();
    m_scrcpyProcess = nullptr;
    emit scrcpyRunningChanged();
}

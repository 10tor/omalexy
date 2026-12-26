#include "voice_agent.h"

#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QHash>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QProcess>
#include <QRegularExpression>
#include <QSaveFile>
#include <QStandardPaths>
#include <QTemporaryFile>
#include <QTimer>
#include <QUrl>
#include <QtEndian>
#include <QtMath>
#include <algorithm>
#include <cmath>
#include <cerrno>
#include <fcntl.h>
#include <memory>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace {

constexpr double kPi = 3.14159265358979323846;

double hzToMel(double hz) {
    return 2595.0 * std::log10(1.0 + hz / 700.0);
}

double melToHz(double mel) {
    return 700.0 * (std::pow(10.0, mel / 2595.0) - 1.0);
}

struct PcmAudio {
    int sampleRate = 16000;
    QVector<double> samples;
};

bool parseWavPcm(const QByteArray &wav, PcmAudio *out, QString *err) {
    if (wav.size() < 44 || wav.mid(0, 4) != "RIFF" || wav.mid(8, 4) != "WAVE") {
        if (err)
            *err = QStringLiteral("Invalid WAV header");
        return false;
    }
    int channels = 1;
    int bitsPerSample = 16;
    int sampleRate = 16000;
    QByteArray pcmData;

    qsizetype pos = 12;
    while (pos + 8 <= wav.size()) {
        const QByteArray chunkId = wav.mid(pos, 4);
        const quint32 chunkSize = qFromLittleEndian<quint32>(
            reinterpret_cast<const uchar *>(wav.constData() + pos + 4));
        pos += 8;
        if (pos + static_cast<qsizetype>(chunkSize) > wav.size())
            break;

        if (chunkId == "fmt " && chunkSize >= 16) {
            const uchar *f = reinterpret_cast<const uchar *>(wav.constData() + pos);
            const quint16 audioFmt = qFromLittleEndian<quint16>(f);
            if (audioFmt != 1) {
                if (err)
                    *err = QStringLiteral("Only PCM WAV supported");
                return false;
            }
            channels = qMax<int>(1, qFromLittleEndian<quint16>(f + 2));
            sampleRate = qMax<int>(8000, static_cast<int>(qFromLittleEndian<quint32>(f + 4)));
            bitsPerSample = qFromLittleEndian<quint16>(f + 14);
        } else if (chunkId == "data") {
            pcmData = wav.mid(pos, static_cast<qsizetype>(chunkSize));
            break;
        }
        pos += static_cast<qsizetype>(chunkSize) + (chunkSize & 1U);
    }

    if (bitsPerSample != 16 || pcmData.isEmpty()) {
        if (err)
            *err = QStringLiteral("Missing 16-bit PCM audio data");
        return false;
    }

    const int bytesPerFrame = channels * 2;
    const int frameCount = pcmData.size() / bytesPerFrame;
    out->sampleRate = sampleRate;
    out->samples.resize(frameCount);
    const uchar *raw = reinterpret_cast<const uchar *>(pcmData.constData());
    for (int i = 0; i < frameCount; ++i) {
        double sum = 0.0;
        for (int ch = 0; ch < channels; ++ch) {
            const qint16 s = qFromLittleEndian<qint16>(raw + i * bytesPerFrame + ch * 2);
            sum += static_cast<double>(s) / 32768.0;
        }
        out->samples[i] = sum / channels;
    }
    return !out->samples.isEmpty();
}

// Iterative Cooley-Tukey radix-2 FFT magnitude spectrum (first nFft/2 + 1 bins)
// using caller-provided scratch buffers to avoid per-frame allocations.
void computePowerSpectrum(const QVector<double> &frame, int nFft,
                          QVector<double> &re, QVector<double> &im,
                          QVector<double> &pwr) {
    re.fill(0.0, nFft);
    im.fill(0.0, nFft);
    const int n = qMin(frame.size(), nFft);
    for (int i = 0; i < n; ++i)
        re[i] = frame[i];

    for (int i = 1, j = 0; i < nFft; ++i) {
        int bit = nFft >> 1;
        for (; j & bit; bit >>= 1)
            j ^= bit;
        j ^= bit;
        if (i < j) {
            qSwap(re[i], re[j]);
            qSwap(im[i], im[j]);
        }
    }
    for (int len = 2; len <= nFft; len <<= 1) {
        const double ang = -2.0 * kPi / len;
        const double wlenRe = std::cos(ang);
        const double wlenIm = std::sin(ang);
        for (int i = 0; i < nFft; i += len) {
            double wRe = 1.0;
            double wIm = 0.0;
            for (int j = 0; j < len / 2; ++j) {
                const double uRe = re[i + j];
                const double uIm = im[i + j];
                const double vRe = re[i + j + len / 2] * wRe - im[i + j + len / 2] * wIm;
                const double vIm = re[i + j + len / 2] * wIm + im[i + j + len / 2] * wRe;
                re[i + j] = uRe + vRe;
                im[i + j] = uIm + vIm;
                re[i + j + len / 2] = uRe - vRe;
                im[i + j + len / 2] = uIm - vIm;
                const double nextWRe = wRe * wlenRe - wIm * wlenIm;
                wIm = wRe * wlenIm + wIm * wlenRe;
                wRe = nextWRe;
            }
        }
    }

    const int half = nFft / 2 + 1;
    if (pwr.size() != half)
        pwr.resize(half);
    for (int k = 0; k < half; ++k)
        pwr[k] = (re[k] * re[k] + im[k] * im[k]) / nFft;
}

} // namespace

VoiceAgent::VoiceAgent(const QString &configDir, QObject *parent)
    : QObject(parent), m_configDir(configDir) {
    loadVoiceprint();
}

VoiceAgent::~VoiceAgent() {
    auto stopProc = [this](QProcess *&p) {
        QProcess *proc = p;
        p = nullptr;
        if (!proc)
            return;
        proc->disconnect(this);
        if (proc->state() != QProcess::NotRunning) {
            proc->closeWriteChannel();
            if (!proc->waitForFinished(150)) {
                proc->terminate();
                if (!proc->waitForFinished(150)) {
                    proc->kill();
                    proc->waitForFinished(300);
                }
            }
        }
        delete proc;
    };
    stopProc(m_ttsProc);
    stopProc(m_agyProc);
}

void VoiceAgent::warmUp(const QString &workDir) {
    ensureTtsWorker();
    const QString dir = (!workDir.isEmpty() && QDir(workDir).exists())
        ? workDir
        : (QDir(QDir::homePath() + "/Work").exists() ? (QDir::homePath() + "/Work") : QDir::homePath());
    ensureAgyWorker(dir);
}

void VoiceAgent::setVoiceMatchEnabled(bool enabled) {
    if (m_voiceMatchEnabled == enabled)
        return;
    m_voiceMatchEnabled = enabled;
    saveVoiceprint();
    emit voiceprintChanged();
}

void VoiceAgent::setTtsVoice(const QString &voice) {
    const QString norm = (voice == QLatin1String("amy")) ? QStringLiteral("amy") : QStringLiteral("ava");
    if (m_ttsVoice == norm)
        return;
    m_ttsVoice = norm;
    saveVoiceprint();
    emit voiceprintChanged();
}

void VoiceAgent::loadVoiceprint() {
    QFile f(QDir(m_configDir).filePath("voiceprint.json"));
    if (!f.open(QIODevice::ReadOnly))
        return;
    const QJsonObject obj = QJsonDocument::fromJson(f.readAll()).object();
    m_sampleCount = obj.value("samples").toInt(0);
    m_voiceMatchEnabled = obj.value("enabled").toBool(true);
    m_threshold = obj.value("threshold").toDouble(0.78);
    const QString savedVoice = obj.value("ttsVoice").toString();
    if (savedVoice == QLatin1String("amy") || savedVoice == QLatin1String("ava"))
        m_ttsVoice = savedVoice;
    m_voiceprint.clear();
    for (const QJsonValue &v : obj.value("embedding").toArray())
        m_voiceprint.append(v.toDouble());
}

void VoiceAgent::saveVoiceprint() const {
    QDir(m_configDir).mkpath(".");
    QJsonArray arr;
    for (double v : m_voiceprint)
        arr.append(v);
    QJsonObject obj{
        {"samples", m_sampleCount},
        {"enabled", m_voiceMatchEnabled},
        {"threshold", m_threshold},
        {"ttsVoice", m_ttsVoice},
        {"embedding", arr},
    };
    const QString vpPath = QDir(m_configDir).filePath("voiceprint.json");
    const QByteArray data = QJsonDocument(obj).toJson(QJsonDocument::Indented);
    const QByteArray tmpPath = QFile::encodeName(vpPath + QStringLiteral(".tmp.%1").arg(::getpid()));
    ::chmod(QFile::encodeName(m_configDir).constData(), 0700);
    ::unlink(tmpPath.constData());
    const int fd = ::open(tmpPath.constData(), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
    if (fd >= 0) {
        ::fchmod(fd, 0600);
        const char *ptr = data.constData();
        qsizetype remaining = data.size();
        bool writeOk = true;
        while (remaining > 0) {
            const ssize_t w = ::write(fd, ptr, static_cast<size_t>(remaining));
            if (w <= 0) {
                if (w < 0 && errno == EINTR)
                    continue;
                writeOk = false;
                break;
            }
            ptr += w;
            remaining -= w;
        }
        if (writeOk && ::fsync(fd) != 0)
            writeOk = false;
        ::close(fd);
        if (!writeOk || ::rename(tmpPath.constData(), QFile::encodeName(vpPath).constData()) != 0)
            ::unlink(tmpPath.constData());
    }
}

QVector<double> VoiceAgent::extractVoiceEmbedding(const QByteArray &wavBytes, QString *errorOut) {
    PcmAudio audio;
    if (!parseWavPcm(wavBytes, &audio, errorOut))
        return {};

    // Pre-emphasis filter to boost vocal formants.
    const int n = audio.samples.size();
    QVector<double> sig(n);
    sig[0] = audio.samples[0];
    for (int i = 1; i < n; ++i)
        sig[i] = audio.samples[i] - 0.97 * audio.samples[i - 1];

    const int frameLen = qBound(160, (audio.sampleRate * 25) / 1000, 1024);
    const int hopLen = qMax(80, (audio.sampleRate * 10) / 1000);
    int nFft = 512;
    while (nFft < frameLen)
        nFft <<= 1;

    struct FrameEnergy {
        int start = 0;
        double rms = 0.0;
    };
    QVector<FrameEnergy> frames;
    double maxRms = 0.0;
    for (int start = 0; start + frameLen <= n; start += hopLen) {
        double sumSq = 0.0;
        for (int i = 0; i < frameLen; ++i) {
            const double s = audio.samples[start + i];
            sumSq += s * s;
        }
        const double rms = std::sqrt(sumSq / frameLen);
        maxRms = qMax(maxRms, rms);
        frames.append({start, rms});
    }

    if (frames.isEmpty() || maxRms < 0.008) {
        if (errorOut)
            *errorOut = QStringLiteral("No speech energy detected in audio");
        return {};
    }

    const double vadThreshold = qMax(0.01, maxRms * 0.16);
    constexpr int kNumFilters = 26;
    constexpr int kNumMfcc = 14; // C1..C14 (skip C0 volume)
    const double lowMel = hzToMel(100.0);
    const double highMel = hzToMel(qMin(7600.0, audio.sampleRate * 0.48));
    QVector<int> melBins(kNumFilters + 2);
    for (int i = 0; i < kNumFilters + 2; ++i) {
        const double m = lowMel + (highMel - lowMel) * i / (kNumFilters + 1);
        const double hz = melToHz(m);
        melBins[i] = qBound(0, static_cast<int>(std::floor((nFft + 1) * hz / audio.sampleRate)), nFft / 2);
    }

    QVector<double> hann(frameLen);
    for (int i = 0; i < frameLen; ++i)
        hann[i] = 0.54 - 0.46 * std::cos((2.0 * kPi * i) / (frameLen - 1));

    // Precompute DCT-II cosine matrix and hoist per-frame scratch buffers.
    static const QVector<double> dctTable = []() {
        QVector<double> t(kNumMfcc * kNumFilters);
        for (int c = 1; c <= kNumMfcc; ++c) {
            for (int m = 0; m < kNumFilters; ++m)
                t[(c - 1) * kNumFilters + m] = std::cos(kPi * c * (m + 0.5) / kNumFilters);
        }
        return t;
    }();

    QVector<double> win(frameLen);
    QVector<double> fftRe(nFft, 0.0);
    QVector<double> fftIm(nFft, 0.0);
    QVector<double> pwr(nFft / 2 + 1, 0.0);
    QVector<double> melLog(kNumFilters, 0.0);
    QVector<double> mfcc(kNumMfcc, 0.0);

    QVector<QVector<double>> mfccList;
    QVector<double> zcrList;
    for (const FrameEnergy &fe : frames) {
        if (fe.rms < vadThreshold)
            continue;
        int zc = 0;
        for (int i = 0; i < frameLen; ++i) {
            win[i] = sig[fe.start + i] * hann[i];
            if (i > 0 && ((audio.samples[fe.start + i] >= 0.0) != (audio.samples[fe.start + i - 1] >= 0.0)))
                ++zc;
        }
        zcrList.append(static_cast<double>(zc) / frameLen);

        computePowerSpectrum(win, nFft, fftRe, fftIm, pwr);
        for (int m = 1; m <= kNumFilters; ++m) {
            const int left = melBins[m - 1];
            const int center = melBins[m];
            const int right = melBins[m + 1];
            double energy = 1e-12;
            for (int k = left; k < center; ++k) {
                if (center > left)
                    energy += pwr[k] * (k - left) / static_cast<double>(center - left);
            }
            for (int k = center; k <= right; ++k) {
                if (right > center)
                    energy += pwr[k] * (right - k) / static_cast<double>(right - center);
            }
            melLog[m - 1] = std::log(energy);
        }

        for (int c = 0; c < kNumMfcc; ++c) {
            double sum = 0.0;
            const int rowOff = c * kNumFilters;
            for (int m = 0; m < kNumFilters; ++m)
                sum += melLog[m] * dctTable[rowOff + m];
            mfcc[c] = sum;
        }
        mfccList.append(mfcc);
    }

    if (mfccList.size() < 5) {
        if (errorOut)
            *errorOut = QStringLiteral("Speech clip too short for voiceprint");
        return {};
    }

    // Embedding: MFCC C1..C14 mean (14) + std (14) + ZCR mean/std (2) = 30 dims.
    const int kDims = kNumMfcc * 2 + 2;
    QVector<double> emb(kDims, 0.0);
    const double count = static_cast<double>(mfccList.size());
    for (const QVector<double> &m : mfccList) {
        for (int i = 0; i < kNumMfcc; ++i)
            emb[i] += m[i];
    }
    for (int i = 0; i < kNumMfcc; ++i)
        emb[i] /= count;

    for (const QVector<double> &m : mfccList) {
        for (int i = 0; i < kNumMfcc; ++i) {
            const double d = m[i] - emb[i];
            emb[kNumMfcc + i] += d * d;
        }
    }
    for (int i = 0; i < kNumMfcc; ++i)
        emb[kNumMfcc + i] = std::sqrt(emb[kNumMfcc + i] / count);

    double zMean = 0.0;
    for (double z : zcrList)
        zMean += z;
    zMean /= zcrList.size();
    double zVar = 0.0;
    for (double z : zcrList)
        zVar += (z - zMean) * (z - zMean);
    emb[kNumMfcc * 2] = zMean * 10.0;
    emb[kNumMfcc * 2 + 1] = std::sqrt(zVar / zcrList.size()) * 10.0;

    double norm = 0.0;
    for (double v : emb)
        norm += v * v;
    norm = std::sqrt(norm);
    if (norm <= 1e-12)
        return {};
    for (double &v : emb)
        v /= norm;
    return emb;
}

double VoiceAgent::cosineSimilarity(const QVector<double> &a, const QVector<double> &b) {
    if (a.isEmpty() || a.size() != b.size())
        return 0.0;
    double dot = 0.0;
    double na = 0.0;
    double nb = 0.0;
    for (int i = 0; i < a.size(); ++i) {
        dot += a[i] * b[i];
        na += a[i] * a[i];
        nb += b[i] * b[i];
    }
    const double denom = std::sqrt(na) * std::sqrt(nb);
    return denom > 1e-12 ? (dot / denom) : 0.0;
}

bool VoiceAgent::enrollSample(const QByteArray &wavBytes, QString *errorOut) {
    const QVector<double> emb = extractVoiceEmbedding(wavBytes, errorOut);
    if (emb.isEmpty())
        return false;

    if (m_voiceprint.size() != emb.size() || m_sampleCount <= 0) {
        m_voiceprint = emb;
        m_sampleCount = 1;
    } else {
        for (int i = 0; i < emb.size(); ++i)
            m_voiceprint[i] = (m_voiceprint[i] * m_sampleCount + emb[i]) / (m_sampleCount + 1);
        double norm = 0.0;
        for (double v : m_voiceprint)
            norm += v * v;
        norm = std::sqrt(norm);
        if (norm > 1e-12) {
            for (double &v : m_voiceprint)
                v /= norm;
        }
        ++m_sampleCount;
    }
    saveVoiceprint();
    emit voiceprintChanged();
    return true;
}

void VoiceAgent::clearVoiceprint() {
    m_voiceprint.clear();
    m_sampleCount = 0;
    QFile::remove(QDir(m_configDir).filePath("voiceprint.json"));
    emit voiceprintChanged();
}

VoiceAgent::VoiceCheck VoiceAgent::verifyVoice(const QByteArray &wavBytes) const {
    VoiceCheck res;
    res.enrolled = isEnrolled();
    res.threshold = m_threshold;
    if (!m_voiceMatchEnabled) {
        res.matched = true;
        res.score = 1.0;
        return res;
    }
    if (!isEnrolled()) {
        // Fail closed when voice matching is enabled without an enrolled voiceprint.
        res.matched = false;
        res.score = 0.0;
        return res;
    }
    QString err;
    const QVector<double> emb = extractVoiceEmbedding(wavBytes, &err);
    if (emb.isEmpty()) {
        res.matched = false;
        res.score = 0.0;
        return res;
    }
    res.score = cosineSimilarity(m_voiceprint, emb);
    res.matched = res.score >= m_threshold;
    return res;
}

bool VoiceAgent::isSensitivePrompt(const QString &text) {
    static const QRegularExpression kSensitive(
        QStringLiteral("\\b(sudo|rm|delete|remove|erase|wipe|format|shutdown|reboot|poweroff|"
                       "git\\s+push|force\\s+push|unlock|password|passwd|ssh|kill|pkill|"
                       "systemctl|pacman|yay|chmod|chown|mkfs|dd|factory\\s+reset)\\b"),
        QRegularExpression::CaseInsensitiveOption);
    return kSensitive.match(text).hasMatch();
}

int VoiceAgent::parseSpokenNumber(const QString &token) {
    const QString t = token.trimmed().toLower();
    bool ok = false;
    const int n = t.toInt(&ok);
    if (ok && n > 0 && n <= 99)
        return n;
    static const QHash<QString, int> kWords{
        {QStringLiteral("one"), 1},       {QStringLiteral("first"), 1},     {QStringLiteral("1st"), 1},
        {QStringLiteral("two"), 2},       {QStringLiteral("second"), 2},    {QStringLiteral("2nd"), 2},
        {QStringLiteral("three"), 3},     {QStringLiteral("third"), 3},     {QStringLiteral("3rd"), 3},
        {QStringLiteral("four"), 4},      {QStringLiteral("fourth"), 4},    {QStringLiteral("4th"), 4},
        {QStringLiteral("five"), 5},      {QStringLiteral("fifth"), 5},     {QStringLiteral("5th"), 5},
        {QStringLiteral("six"), 6},       {QStringLiteral("sixth"), 6},     {QStringLiteral("6th"), 6},
        {QStringLiteral("seven"), 7},     {QStringLiteral("seventh"), 7},   {QStringLiteral("7th"), 7},
        {QStringLiteral("eight"), 8},     {QStringLiteral("eighth"), 8},    {QStringLiteral("8th"), 8},
        {QStringLiteral("nine"), 9},      {QStringLiteral("ninth"), 9},     {QStringLiteral("9th"), 9},
        {QStringLiteral("ten"), 10},      {QStringLiteral("tenth"), 10},    {QStringLiteral("10th"), 10},
        {QStringLiteral("eleven"), 11},   {QStringLiteral("eleventh"), 11}, {QStringLiteral("11th"), 11},
        {QStringLiteral("twelve"), 12},   {QStringLiteral("twelfth"), 12},  {QStringLiteral("12th"), 12},
    };
    return kWords.value(t, -1);
}

int VoiceAgent::extractWorkspaceFromPrompt(const QString &text) {
    static const QRegularExpression kWsAfter(
        QStringLiteral("\\bworkspace\\s+(?:number\\s+)?(\\d+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|1st|2nd|3rd|\\d+th)\\b"),
        QRegularExpression::CaseInsensitiveOption);
    if (const QRegularExpressionMatch m = kWsAfter.match(text); m.hasMatch()) {
        const int v = parseSpokenNumber(m.captured(1));
        if (v > 0)
            return v;
    }
    static const QRegularExpression kWsBefore(
        QStringLiteral("\\b(\\d+|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|\\d+(?:st|nd|rd|th))\\s+workspace\\b"),
        QRegularExpression::CaseInsensitiveOption);
    if (const QRegularExpressionMatch m = kWsBefore.match(text); m.hasMatch()) {
        const int v = parseSpokenNumber(m.captured(1));
        if (v > 0)
            return v;
    }
    return -1;
}

VoiceAgent::FastDesktopCommand VoiceAgent::parseFastDesktopCommand(const QString &text) {
    FastDesktopCommand cmd;
    const QString trimmed = text.trimmed();
    const QString low = trimmed.toLower();
    if (trimmed.isEmpty())
        return cmd;

    // Complex coding, file, web research, price checks, or general Q&A requests go straight to Gemini (`agy`).
    static const QRegularExpression kAgentOnly(
        QStringLiteral("\\b(explain|why|how\\s+(?:much|many|do|does|to|can|long)|what(?:'s|\\s+is|\\s+are)\\s+(?:the\\s+)?(?!time\\b|date\\b|day\\b|(?:device|system|laptop)\\s+status)|"
                       "price|pricing|cost|worth|compare|recommend|difference|specs|spec|review|"
                       "weather|news|who\\s+|where\\s+|when\\s+|tell\\s+me|summarize|write\\s+a|create\\s+a|refactor|debug|fix\\s+the|"
                       "git\\b|compile|build\\s+the|test\\s+the|find\\s+in|edit\\s+file|terminal\\s+command|console)\\b"),
        QRegularExpression::CaseInsensitiveOption);
    if (kAgentOnly.match(low).hasMatch())
        return cmd;

    cmd.workspaceId = extractWorkspaceFromPrompt(trimmed);

    // Move active window to workspace N
    if (cmd.workspaceId > 0
        && (low.contains(QStringLiteral("move window")) || low.contains(QStringLiteral("move this"))
            || low.contains(QStringLiteral("send window")) || low.contains(QStringLiteral("send this")))) {
        cmd.kind = FastDesktopCommand::MoveWindowToWorkspace;
        cmd.label = QStringLiteral("workspace %1").arg(cmd.workspaceId);
        return cmd;
    }

    // Volume & brightness controls
    static const QRegularExpression kVolSet(
        QStringLiteral("\\bvolume\\s+(?:to\\s+|at\\s+)?(\\d{1,3})\\b"),
        QRegularExpression::CaseInsensitiveOption);
    if (const QRegularExpressionMatch m = kVolSet.match(low); m.hasMatch()) {
        cmd.kind = FastDesktopCommand::SetVolume;
        cmd.intValue = qBound(0, m.captured(1).toInt(), 150);
        return cmd;
    }
    if (low.contains(QStringLiteral("volume up")) || low.contains(QStringLiteral("increase volume"))
        || low.contains(QStringLiteral("louder")) || low.contains(QStringLiteral("turn up the volume"))) {
        cmd.kind = FastDesktopCommand::AdjustVolume;
        cmd.intValue = 10;
        return cmd;
    }
    if (low.contains(QStringLiteral("volume down")) || low.contains(QStringLiteral("decrease volume"))
        || low.contains(QStringLiteral("quieter")) || low.contains(QStringLiteral("turn down the volume"))) {
        cmd.kind = FastDesktopCommand::AdjustVolume;
        cmd.intValue = -10;
        return cmd;
    }

    static const QRegularExpression kBriSet(
        QStringLiteral("\\bbrightness\\s+(?:to\\s+|at\\s+)?(\\d{1,3})\\b"),
        QRegularExpression::CaseInsensitiveOption);
    if (const QRegularExpressionMatch m = kBriSet.match(low); m.hasMatch()) {
        cmd.kind = FastDesktopCommand::SetBrightness;
        cmd.intValue = qBound(5, m.captured(1).toInt(), 100);
        return cmd;
    }
    if (low.contains(QStringLiteral("brightness up")) || low.contains(QStringLiteral("increase brightness"))
        || low.contains(QStringLiteral("brighter"))) {
        cmd.kind = FastDesktopCommand::AdjustBrightness;
        cmd.intValue = 15;
        return cmd;
    }
    if (low.contains(QStringLiteral("brightness down")) || low.contains(QStringLiteral("decrease brightness"))
        || low.contains(QStringLiteral("dimmer"))) {
        cmd.kind = FastDesktopCommand::AdjustBrightness;
        cmd.intValue = -15;
        return cmd;
    }

    // Window / lock quick controls
    if (low.size() <= 45) {
        if (low.contains(QStringLiteral("close window")) || low.contains(QStringLiteral("close this window"))
            || low.contains(QStringLiteral("close active window"))) {
            cmd.kind = FastDesktopCommand::WindowAction;
            cmd.label = QStringLiteral("close");
            return cmd;
        }
        if (low.contains(QStringLiteral("fullscreen")) || low.contains(QStringLiteral("full screen"))) {
            cmd.kind = FastDesktopCommand::WindowAction;
            cmd.label = QStringLiteral("fullscreen");
            return cmd;
        }
        if (low.contains(QStringLiteral("toggle float")) || low.contains(QStringLiteral("float window"))) {
            cmd.kind = FastDesktopCommand::WindowAction;
            cmd.label = QStringLiteral("float");
            return cmd;
        }
        if (low.contains(QStringLiteral("lock screen")) || low.contains(QStringLiteral("lock my laptop"))
            || low.contains(QStringLiteral("lock laptop"))) {
            cmd.kind = FastDesktopCommand::LockScreen;
            return cmd;
        }
    }

    // Known website mapping
    struct SiteEntry {
        const char *needle;
        const char *url;
        const char *match;
        const char *label;
    };
    static const SiteEntry kSites[] = {
        {"youtube music", "https://music.youtube.com", "music.youtube.com", "YouTube Music"},
        {"youtube",       "https://www.youtube.com",   "youtube.com",       "YouTube"},
        {"gmail",         "https://mail.google.com",   "mail.google.com",   "Gmail"},
        {"google drive",  "https://drive.google.com",  "drive.google.com",  "Google Drive"},
        {"google maps",   "https://maps.google.com",   "maps.google.com",   "Google Maps"},
        {"google photos", "https://photos.google.com", "photos.google.com", "Google Photos"},
        {"chatgpt",       "https://chatgpt.com",       "chatgpt.com",       "ChatGPT"},
        {"gemini",        "https://gemini.google.com", "gemini.google.com", "Gemini"},
        {"claude",        "https://claude.ai",         "claude.ai",         "Claude"},
        {"github",        "https://github.com",        "github.com",        "GitHub"},
        {"whatsapp",      "https://web.whatsapp.com",  "web.whatsapp.com",  "WhatsApp"},
        {"reddit",        "https://www.reddit.com",    "reddit.com",        "Reddit"},
        {"spotify",       "https://open.spotify.com",  "open.spotify.com",  "Spotify"},
        {"netflix",       "https://www.netflix.com",   "netflix.com",       "Netflix"},
    };

    for (const SiteEntry &s : kSites) {
        if (low.contains(QLatin1String(s.needle))) {
            cmd.url = QString::fromLatin1(s.url);
            cmd.urlMatch = QString::fromLatin1(s.match);
            cmd.label = QString::fromLatin1(s.label);
            break;
        }
    }

    // Explicit URL or domain (e.g. "open github.com" / "open localhost:3000")
    if (cmd.url.isEmpty()) {
        static const QRegularExpression kDomainRe(
            QStringLiteral("\\b((?:https?://)?(?:[a-z0-9-]+\\.)+(?:com|org|net|io|dev|ai|app|in|co|tv|fm)(?:/[^\\s]*)?|https?://localhost(?::\\d+)?(?:/[^\\s]*)?)\\b"),
            QRegularExpression::CaseInsensitiveOption);
        if (const QRegularExpressionMatch m = kDomainRe.match(trimmed); m.hasMatch()) {
            QString raw = m.captured(1);
            if (!raw.startsWith(QStringLiteral("http://"), Qt::CaseInsensitive)
                && !raw.startsWith(QStringLiteral("https://"), Qt::CaseInsensitive)) {
                raw = QStringLiteral("https://") + raw;
            }
            cmd.url = raw;
            cmd.urlMatch = QUrl(raw).host();
            cmd.label = cmd.urlMatch;
        }
    }

    // Play / Search+Play extraction (e.g., "open YouTube Music on workspace 6 and play Starboy",
    // "On workspace 2 open YouTube Music and play the music, one of the girls")
    auto cleanPlayQuery = [](QString q) {
        q = q.trimmed();
        // Strip leading filler nouns ("the music, <song>", "the song <song>", "track: <song>")
        static const QRegularExpression kLeadFiller(
            QStringLiteral("^(?:(?:a|the)\\s+)?(?:song|track|music|video)(?:\\s+(?:named|called))?(?:[,:\\s]+|$)"),
            QRegularExpression::CaseInsensitiveOption);
        static const QRegularExpression kTrimTail(
            QStringLiteral("(?:[,.!?]?\\s+(?:and\\s+)?(?:play|select|click)\\s+(?:it|that|the\\s+(?:music|song|track|first).*)|"
                           "[,.!?]?\\s+(?:i\\s+caught\\s+what|could\\s+you\\s+repeat|sorry\\s+i\\s+could\\s+not).*|"
                           "[,;]?\\s+(?:on|in)\\s+(?:youtube\\s+music|youtube|spotify|brave(?:\\s+browser)?|workspace\\s+\\w+|(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\\d+(?:st|nd|rd|th)?)\\s+workspace).*)$"),
            QRegularExpression::CaseInsensitiveOption);
        for (int pass = 0; pass < 4; ++pass)
            q.remove(kTrimTail);
        q.remove(kLeadFiller);
        q.remove(QRegularExpression(QStringLiteral("[?.!,]+$")));
        return q.trimmed();
    };

    // Imperative Play / Search+Play only: do NOT trigger on "which I can play GTA 6 on".
    static const QRegularExpression kImperativePlay(
        QStringLiteral("(?:^|(?:and|then|,)\\s+|\\b(?:please|can\\s+you|could\\s+you|hey)\\s+)(?:play|listen\\s+to)\\s+(.+)$"),
        QRegularExpression::CaseInsensitiveOption);
    static const QRegularExpression kModalPlay(
        QStringLiteral("\\b(?:can|could|to|will|would|might|should|able\\s+to|let\\s+me)\\s+play\\b"),
        QRegularExpression::CaseInsensitiveOption);
    const bool hasMusicSite = low.contains(QStringLiteral("youtube music"))
        || low.contains(QStringLiteral("youtube"))
        || low.contains(QStringLiteral("spotify"));
    const bool hasImperativeSearch = low.startsWith(QStringLiteral("search youtube"))
        || low.startsWith(QStringLiteral("search google"))
        || low.contains(QStringLiteral("search youtube music for"))
        || low.contains(QStringLiteral("search youtube for"));

    if ((!kModalPlay.match(low).hasMatch() && kImperativePlay.match(trimmed).hasMatch()) || hasImperativeSearch) {
        static const QRegularExpression kSearchFor(
            QStringLiteral("\\bsearch\\s+(?:on\\s+|in\\s+)?(?:youtube\\s+music|youtube|google|spotify)?\\s*(?:for\\s+)?(.+)$"),
            QRegularExpression::CaseInsensitiveOption);

        const bool asksPlay = hasMusicSite || kImperativePlay.match(trimmed).hasMatch();
        QString q;
        if (const QRegularExpressionMatch m = kImperativePlay.match(trimmed); m.hasMatch() && !kModalPlay.match(low).hasMatch()) {
            const QString cand = cleanPlayQuery(m.captured(1));
            if (!cand.isEmpty() && cand.compare(QStringLiteral("music"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("the music"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("youtube music"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("youtube"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("it"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("this"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("something"), Qt::CaseInsensitive) != 0
                && cand.compare(QStringLiteral("the first one"), Qt::CaseInsensitive) != 0) {
                q = cand;
            }
        }
        if (q.isEmpty() && hasImperativeSearch) {
            if (const QRegularExpressionMatch m = kSearchFor.match(trimmed); m.hasMatch()) {
                q = cleanPlayQuery(m.captured(1));
            }
        }

        if (!q.isEmpty()) {
            if (cmd.url.isEmpty() && (low.contains(QStringLiteral("google")) || !asksPlay)) {
                const QString enc = QString::fromUtf8(QUrl::toPercentEncoding(q));
                cmd.kind = FastDesktopCommand::OpenUrl;
                cmd.url = low.contains(QStringLiteral("youtube music"))
                    ? QStringLiteral("https://music.youtube.com/search?q=%1").arg(enc)
                    : (low.contains(QStringLiteral("youtube"))
                           ? QStringLiteral("https://www.youtube.com/results?search_query=%1").arg(enc)
                           : QStringLiteral("https://www.google.com/search?q=%1").arg(enc));
                cmd.label = q;
                return cmd;
            }
            if (asksPlay || cmd.urlMatch.contains(QStringLiteral("youtube"))) {
                cmd.kind = FastDesktopCommand::BrowserPlay;
                if (cmd.url.isEmpty()) {
                    cmd.url = QStringLiteral("https://music.youtube.com");
                    cmd.urlMatch = QStringLiteral("music.youtube.com");
                    cmd.label = QStringLiteral("YouTube Music");
                }
                cmd.query = q;
                return cmd;
            }
        }
    }

    // Open known site / URL (optionally on workspace N)
    if (!cmd.url.isEmpty()
        && (low.contains(QStringLiteral("open")) || low.contains(QStringLiteral("go to"))
            || low.contains(QStringLiteral("launch")) || low.contains(QStringLiteral("show")))) {
        cmd.kind = FastDesktopCommand::OpenUrl;
        return cmd;
    }

    // Open desktop application (e.g. "open Brave on workspace 6", "open terminal", "open discord")
    static const QRegularExpression kOpenApp(
        QStringLiteral("\\b(?:open|launch|start)\\s+(?:the\\s+)?([a-z0-9][a-z0-9\\s._-]{1,30})"),
        QRegularExpression::CaseInsensitiveOption);
    if (const QRegularExpressionMatch m = kOpenApp.match(trimmed); m.hasMatch()) {
        QString app = m.captured(1).trimmed();
        app.remove(QRegularExpression(
            QStringLiteral("\\s+(?:on|in|to)\\s+(?:workspace\\s+\\w+|(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\\d+(?:st|nd|rd|th)?)\\s+workspace).*$"),
            QRegularExpression::CaseInsensitiveOption));
        app.remove(QRegularExpression(QStringLiteral("[?.!,]+$")));
        app = app.trimmed();
        if (!app.isEmpty() && !app.startsWith(QStringLiteral("workspace"), Qt::CaseInsensitive)) {
            cmd.kind = FastDesktopCommand::LaunchApp;
            cmd.label = app;
            return cmd;
        }
    }

    // Pure switch workspace
    if (cmd.workspaceId > 0
        && (low.contains(QStringLiteral("switch")) || low.contains(QStringLiteral("go to"))
            || low.contains(QStringLiteral("open workspace")) || low.startsWith(QStringLiteral("workspace")))) {
        cmd.kind = FastDesktopCommand::SwitchWorkspace;
        cmd.label = QStringLiteral("workspace %1").arg(cmd.workspaceId);
        return cmd;
    }

    return cmd;
}

void VoiceAgent::transcribeWav(
    const QByteArray &wavBytes,
    std::function<void(bool ok, const QString &text, const QString &error)> callback) {
    const QString sw = QStandardPaths::findExecutable(QStringLiteral("superwhisper"));
    if (sw.isEmpty()) {
        callback(false, QString(), QStringLiteral("superwhisper CLI not found"));
        return;
    }

    auto *tmp = new QTemporaryFile(QDir::tempPath() + "/omalexy_watch_XXXXXX.wav", this);
    if (!tmp->open()) {
        tmp->deleteLater();
        callback(false, QString(), QStringLiteral("Unable to allocate temp WAV"));
        return;
    }
    tmp->write(wavBytes);
    tmp->flush();
    tmp->close();

    const qint64 startedEpochSec = QDateTime::currentSecsSinceEpoch();
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc, tmp, sw, startedEpochSec, callback](int exitCode, QProcess::ExitStatus) {
        const QByteArray out = proc->readAllStandardOutput();
        const QByteArray errOut = proc->readAllStandardError();
        proc->deleteLater();

        if (exitCode != 0) {
            tmp->deleteLater();
            callback(false, QString(), QString::fromUtf8(errOut.isEmpty() ? out : errOut).trimmed());
            return;
        }
        const QJsonObject trObj = QJsonDocument::fromJson(out).object();
        if (!trObj.value("ok").toBool(false)) {
            tmp->deleteLater();
            callback(false, QString(), trObj.value("error").toString(QStringLiteral("Superwhisper failed")));
            return;
        }
        const int targetSession = trObj.value("session_id").toInt(-1);

        // `superwhisper transcribe` queues asynchronously and returns immediately;
        // keep the temp WAV file alive and poll `superwhisper read` until `targetSession` completes.
        auto attempts = std::make_shared<int>(0);
        auto pollFn = std::make_shared<std::function<void()>>();
        *pollFn = [this, tmp, sw, targetSession, startedEpochSec, attempts, pollFn, callback]() {
            ++(*attempts);
            auto *readProc = new QProcess(this);
            connect(readProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                    this, [this, readProc, tmp, sw, targetSession, startedEpochSec, attempts, pollFn, callback](int rc, QProcess::ExitStatus) {
                const QByteArray rOut = readProc->readAllStandardOutput().trimmed();
                readProc->deleteLater();

                if (rc == 0 && !rOut.isEmpty() && rOut != "null") {
                    const QJsonObject rObj = QJsonDocument::fromJson(rOut).object();
                    const int sid = rObj.value("session_id").toInt(-1);
                    if (targetSession < 0 || sid == targetSession) {
                        const QString directText = rObj.value("text").toString().trimmed();
                        if (!directText.isEmpty()) {
                            *pollFn = nullptr;
                            tmp->deleteLater();
                            callback(true, directText, QString());
                            return;
                        }
                        if (rObj.contains("warning") || rObj.contains("error")) {
                            *pollFn = nullptr;
                            auto *histProc = new QProcess(this);
                            connect(histProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                                    this, [histProc, tmp, rObj, startedEpochSec, callback](int hrc, QProcess::ExitStatus) {
                                const QByteArray hOut = histProc->readAllStandardOutput();
                                histProc->deleteLater();
                                tmp->deleteLater();
                                if (hrc == 0) {
                                    const QJsonArray items = QJsonDocument::fromJson(hOut).object().value("items").toArray();
                                    if (!items.isEmpty()) {
                                        const QJsonObject first = items.first().toObject();
                                        const qint64 ts = first.value("timestamp").toString().toLongLong();
                                        if (ts == 0 || ts >= startedEpochSec - 5) {
                                            const QJsonObject meta = first.value("metadata").toObject();
                                            QString txt = meta.value("result").toString().trimmed();
                                            if (txt.isEmpty())
                                                txt = meta.value("llmResult").toString().trimmed();
                                            if (txt.isEmpty())
                                                txt = meta.value("rawResult").toString().trimmed();
                                            if (!txt.isEmpty()) {
                                                callback(true, txt, QString());
                                                return;
                                            }
                                        }
                                    }
                                }
                                const QString warn = rObj.value("warning").toString(rObj.value("error").toString());
                                callback(false, QString(), warn.isEmpty() ? QStringLiteral("No speech detected") : warn);
                            });
                            histProc->start(sw, {QStringLiteral("history"), QStringLiteral("list"), QStringLiteral("--limit"), QStringLiteral("1")});
                            return;
                        }
                    }
                }

                if (*attempts < 35) {
                    const int delayMs = (*attempts <= 6) ? 200 : ((*attempts <= 20) ? 400 : 800);
                    QTimer::singleShot(delayMs, this, [pollFn]() {
                        if (*pollFn)
                            (*pollFn)();
                    });
                } else {
                    *pollFn = nullptr;
                    tmp->deleteLater();
                    callback(false, QString(), QStringLiteral("Superwhisper timed out"));
                }
            });
            readProc->start(sw, {QStringLiteral("read")});
        };
        QTimer::singleShot(140, this, [pollFn]() {
            if (*pollFn)
                (*pollFn)();
        });
    });
    proc->start(sw, {QStringLiteral("transcribe"), tmp->fileName()});
}

bool VoiceAgent::ensureAgyWorker(const QString &workDir) {
    if (m_agyProc && m_agyProc->state() != QProcess::NotRunning)
        return true;

    const QString agy = QStandardPaths::findExecutable(QStringLiteral("agy"));
    if (agy.isEmpty())
        return false;

    if (m_agyProc) {
        m_agyProc->deleteLater();
        m_agyProc = nullptr;
    }
    m_agyStdoutBuf.clear();
    m_agyPendingWrite.clear();
    m_agyStarted = false;
    m_agyWorkDir = workDir;

    auto *proc = new QProcess(this);
    if (!workDir.isEmpty() && QDir(workDir).exists())
        proc->setWorkingDirectory(workDir);

    if (!m_agyTimeout) {
        m_agyTimeout = new QTimer(this);
        m_agyTimeout->setSingleShot(true);
        connect(m_agyTimeout, &QTimer::timeout, this, [this]() {
            if (!m_agyBusy)
                return;
            m_agyBusy = false;
            auto cb = std::move(m_agyCallback);
            m_agyCallback = nullptr;
            if (m_agyProc && m_agyProc->state() != QProcess::NotRunning) {
                m_agyProc->kill();
            }
            if (cb)
                cb(false, QString(), QStringLiteral("AI agent timed out"));
        });
    }

    connect(proc, &QProcess::readyReadStandardOutput, this, [this, proc]() {
        if (proc != m_agyProc)
            return;
        m_agyStdoutBuf.append(proc->readAllStandardOutput());
        QList<QByteArray> lines;
        qsizetype offset = 0;
        while (true) {
            const qsizetype nl = m_agyStdoutBuf.indexOf('\n', offset);
            if (nl < 0)
                break;
            lines.append(m_agyStdoutBuf.mid(offset, nl - offset).trimmed());
            offset = nl + 1;
        }
        if (offset >= m_agyStdoutBuf.size())
            m_agyStdoutBuf.clear();
        else if (offset > 0)
            m_agyStdoutBuf.remove(0, offset);
        for (const QByteArray &line : std::as_const(lines)) {
            if (line.isEmpty())
                continue;
            const QJsonObject obj = QJsonDocument::fromJson(line).object();
            if (obj.value("event").toString() != QLatin1String("result"))
                continue;
            if (m_agyTimeout)
                m_agyTimeout->stop();
            if (!m_agyBusy)
                continue;
            m_agyBusy = false;
            auto cb = std::move(m_agyCallback);
            m_agyCallback = nullptr;
            const QJsonObject res = obj.value("result").toObject();
            const QString status = res.value("status").toString();
            const QString reply = res.value("response").toString().trimmed();
            const QString err = res.value("error").toString().trimmed();
            if (cb) {
                if (status == QLatin1String("SUCCESS"))
                    cb(true, reply.isEmpty() ? QStringLiteral("Done.") : reply, QString());
                else
                    cb(false, QString(), err.isEmpty() ? QStringLiteral("Agent execution failed") : err);
            }
        }
    });

    connect(proc, &QProcess::started, this, [this, proc]() {
        if (proc != m_agyProc)
            return;
        m_agyStarted = true;
        if (!m_agyPendingWrite.isEmpty()) {
            const QByteArray payload = std::move(m_agyPendingWrite);
            m_agyPendingWrite.clear();
            proc->write(payload);
        }
    });

    connect(proc, &QProcess::errorOccurred, this, [this, proc](QProcess::ProcessError err) {
        if (err != QProcess::FailedToStart)
            return;
        if (proc == m_agyProc) {
            if (m_agyTimeout)
                m_agyTimeout->stop();
            m_agyProc = nullptr;
            m_agyStarted = false;
            m_agyPendingWrite.clear();
            m_agyStdoutBuf.clear();
            if (m_agyBusy) {
                m_agyBusy = false;
                auto cb = std::move(m_agyCallback);
                m_agyCallback = nullptr;
                if (cb)
                    cb(false, QString(), QStringLiteral("Failed to start AI agent"));
            }
        }
        proc->deleteLater();
    });

    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
        if (proc == m_agyProc) {
            if (m_agyTimeout)
                m_agyTimeout->stop();
            m_agyProc = nullptr;
            m_agyStarted = false;
            m_agyPendingWrite.clear();
            m_agyStdoutBuf.clear();
            if (m_agyBusy) {
                m_agyBusy = false;
                auto cb = std::move(m_agyCallback);
                m_agyCallback = nullptr;
                if (cb)
                    cb(false, QString(), QStringLiteral("AI agent exited unexpectedly"));
            }
        }
        proc->deleteLater();
    });

    m_agyProc = proc;
    proc->start(agy, {
        QStringLiteral("--effort"), QStringLiteral("low"),
        QStringLiteral("--disable-slash-commands"),
        QStringLiteral("--dangerously-skip-permissions"),
        QStringLiteral("--input-format"), QStringLiteral("stream-json"),
        QStringLiteral("--output-format"), QStringLiteral("stream-json")
    });
    return m_agyProc != nullptr;
}

void VoiceAgent::runAgyOneShot(
    const QString &instruction,
    const QString &workDir,
    std::function<void(bool ok, const QString &reply, const QString &error)> callback) {
    const QString agy = QStandardPaths::findExecutable(QStringLiteral("agy"));
    if (agy.isEmpty()) {
        callback(false, QString(), QStringLiteral("agy CLI not found"));
        return;
    }

    auto *proc = new QProcess(this);
    if (!workDir.isEmpty() && QDir(workDir).exists())
        proc->setWorkingDirectory(workDir);

    auto *timer = new QTimer(proc);
    timer->setSingleShot(true);
    connect(timer, &QTimer::timeout, proc, [proc]() {
        if (proc->state() != QProcess::NotRunning)
            proc->kill();
    });
    timer->start(90000);

    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [proc, callback](int exitCode, QProcess::ExitStatus status) {
        const QString out = QString::fromUtf8(proc->readAllStandardOutput()).trimmed();
        const QString err = QString::fromUtf8(proc->readAllStandardError()).trimmed();
        proc->deleteLater();
        if (status != QProcess::NormalExit || exitCode != 0) {
            callback(false, QString(), err.isEmpty() ? QStringLiteral("Agent execution failed") : err);
            return;
        }
        callback(true, out.isEmpty() ? QStringLiteral("Done.") : out, QString());
    });

    proc->start(agy, {QStringLiteral("--effort"), QStringLiteral("low"),
                      QStringLiteral("--disable-slash-commands"),
                      QStringLiteral("--dangerously-skip-permissions"),
                      QStringLiteral("--output-format"), QStringLiteral("text"),
                      QStringLiteral("-p"), instruction});
}

void VoiceAgent::runAgyPrompt(
    const QString &prompt,
    const QString &workDir,
    std::function<void(bool ok, const QString &reply, const QString &error)> callback) {
    const QString instruction = QStringLiteral(
        "Voice request from user's desk watch. Act as a fast, capable Gemini Assistant + Omarchy Linux desktop operator. "
        "You have full access to web search (`search_web`, `read_url_content`) for live prices/facts/news, desktop control "
        "(Hyprland 0.57.2 Lua IPC: `hyprctl dispatch 'hl.dsp.focus({ workspace = N })'`, "
        "`hyprctl dispatch 'hl.dsp.window.move({ workspace = \"N\", follow = true })'`, `setsid brave --new-window URL >/dev/null 2>&1 &`), "
        "and live Brave tab DOM control (`omalexy-browser tabs/open/dom/type/click/wait-click/play`). "
        "Execute actions when asked, search the web when asked for info/prices/facts, and reply in 1-3 short natural spoken sentences "
        "with no markdown, bullets, asterisks, or URLs: %1")
        .arg(prompt);

    if (!m_agyBusy && (m_agyWorkDir.isEmpty() || m_agyWorkDir == workDir) && ensureAgyWorker(workDir)) {
        m_agyBusy = true;
        m_agyCallback = callback;
        if (m_agyTimeout)
            m_agyTimeout->start(90000);
        const QJsonObject payload{
            {QStringLiteral("event"), QStringLiteral("user")},
            {QStringLiteral("message"), QJsonObject{
                {QStringLiteral("role"), QStringLiteral("user")},
                {QStringLiteral("content"), instruction}
            }}
        };
        const QByteArray line = QJsonDocument(payload).toJson(QJsonDocument::Compact) + '\n';
        if (m_agyStarted && m_agyProc->state() == QProcess::Running)
            m_agyProc->write(line);
        else
            m_agyPendingWrite.append(line);
        return;
    }

    runAgyOneShot(instruction, workDir, std::move(callback));
}

bool VoiceAgent::ensureTtsWorker() {
    if (m_ttsProc && m_ttsProc->state() != QProcess::NotRunning)
        return true;

    const QString dataBase = QDir::homePath() + QStringLiteral("/.local/share/omalexy");
    const QString pyExe = dataBase + QStringLiteral("/tts-venv/bin/python");
    const QString workerScript = dataBase + QStringLiteral("/tts_worker.py");
    if (!QFile::exists(pyExe) || !QFile::exists(workerScript))
        return false;

    if (m_ttsProc) {
        m_ttsProc->deleteLater();
        m_ttsProc = nullptr;
    }
    m_ttsWorkerReady = false;
    m_ttsStdoutBuf.clear();

    auto *proc = new QProcess(this);
    connect(proc, &QProcess::readyReadStandardOutput, this, [this, proc]() {
        if (proc != m_ttsProc)
            return;
        m_ttsStdoutBuf.append(proc->readAllStandardOutput());
        QList<QByteArray> lines;
        qsizetype offset = 0;
        while (true) {
            const qsizetype nl = m_ttsStdoutBuf.indexOf('\n', offset);
            if (nl < 0)
                break;
            lines.append(m_ttsStdoutBuf.mid(offset, nl - offset).trimmed());
            offset = nl + 1;
        }
        if (offset >= m_ttsStdoutBuf.size())
            m_ttsStdoutBuf.clear();
        else if (offset > 0)
            m_ttsStdoutBuf.remove(0, offset);
        for (const QByteArray &line : std::as_const(lines)) {
            if (line.isEmpty())
                continue;
            const QJsonObject obj = QJsonDocument::fromJson(line).object();
            if (obj.value("ready").toBool(false)) {
                m_ttsWorkerReady = true;
                dispatchNextTts();
                continue;
            }
            if (!m_ttsInFlight || m_ttsQueue.isEmpty())
                continue;
            const TtsPending item = m_ttsQueue.dequeue();
            m_ttsInFlight = false;
            QByteArray wav;
            if (obj.value("ok").toBool(false)) {
                QFile f(item.wavPath);
                if (f.open(QIODevice::ReadOnly))
                    wav = f.readAll();
            }
            QFile::remove(item.wavPath);
            if (!wav.isEmpty())
                item.callback(true, wav);
            else
                synthesizeSpeechFallback(item.text, item.callback);
            dispatchNextTts();
        }
    });

    connect(proc, &QProcess::errorOccurred, this, [this, proc](QProcess::ProcessError err) {
        if (err != QProcess::FailedToStart)
            return;
        if (proc == m_ttsProc) {
            m_ttsProc = nullptr;
            m_ttsWorkerReady = false;
            m_ttsInFlight = false;
            m_ttsStdoutBuf.clear();
            while (!m_ttsQueue.isEmpty()) {
                const TtsPending item = m_ttsQueue.dequeue();
                QFile::remove(item.wavPath);
                synthesizeSpeechFallback(item.text, item.callback);
            }
        }
        proc->deleteLater();
    });

    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int, QProcess::ExitStatus) {
        if (proc == m_ttsProc) {
            m_ttsProc = nullptr;
            m_ttsWorkerReady = false;
            m_ttsInFlight = false;
            m_ttsStdoutBuf.clear();
            while (!m_ttsQueue.isEmpty()) {
                const TtsPending item = m_ttsQueue.dequeue();
                QFile::remove(item.wavPath);
                synthesizeSpeechFallback(item.text, item.callback);
            }
        }
        proc->deleteLater();
    });

    m_ttsProc = proc;
    proc->start(pyExe, {workerScript});
    return m_ttsProc != nullptr;
}

void VoiceAgent::dispatchNextTts() {
    if (!m_ttsWorkerReady || m_ttsInFlight || m_ttsQueue.isEmpty() || !m_ttsProc)
        return;
    const TtsPending &item = m_ttsQueue.head();
    m_ttsInFlight = true;
    const QJsonObject req{
        {QStringLiteral("id"), item.id},
        {QStringLiteral("voice"), item.voice},
        {QStringLiteral("text"), item.text},
        {QStringLiteral("out"), item.wavPath}
    };
    m_ttsProc->write(QJsonDocument(req).toJson(QJsonDocument::Compact) + '\n');
}

void VoiceAgent::synthesizeSpeechWav(const QString &text,
                                     std::function<void(bool ok, const QByteArray &wavBytes)> callback) {
    QString clean = text.simplified();
    clean.remove(QRegularExpression(QStringLiteral("[*`#_~]+")));
    if (clean.isEmpty()) {
        callback(false, {});
        return;
    }

    if (ensureTtsWorker()) {
        auto *tmp = new QTemporaryFile(QDir::tempPath() + QStringLiteral("/omalexy_wtts_XXXXXX.wav"), this);
        if (tmp->open()) {
            const QString wavPath = tmp->fileName();
            tmp->setAutoRemove(false);
            tmp->close();
            tmp->deleteLater();
            m_ttsQueue.enqueue(TtsPending{
                QString::number(m_ttsNextId++),
                m_ttsVoice,
                clean,
                wavPath,
                std::move(callback)
            });
            dispatchNextTts();
            return;
        }
        tmp->deleteLater();
    }

    synthesizeSpeechFallback(clean, std::move(callback));
}

void VoiceAgent::synthesizeSpeechFallback(const QString &clean,
                                          std::function<void(bool ok, const QByteArray &wavBytes)> callback) {

    const QString dataBase = QDir::homePath() + "/.local/share/omalexy";
    const QString edgeExe = dataBase + "/tts-venv/bin/edge-tts";
    const QString piperExe = dataBase + "/tts-venv/bin/piper";
    const QString piperModel = dataBase + "/piper/en_US-amy-medium.onnx";
    const QString ffmpeg = QStandardPaths::findExecutable(QStringLiteral("ffmpeg"));

    auto runPiperOrEspeak = [this, clean, piperExe, piperModel, ffmpeg, callback]() {
        auto *tmp = new QTemporaryFile(QDir::tempPath() + "/omalexy_tts_XXXXXX.wav", this);
        if (!tmp->open()) {
            tmp->deleteLater();
            callback(false, {});
            return;
        }
        const QString wavPath = tmp->fileName();
        tmp->close();

        if (QFile::exists(piperExe) && QFile::exists(piperModel)) {
            auto *proc = new QProcess(this);
            connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                    this, [proc, tmp, wavPath, callback](int exitCode, QProcess::ExitStatus) {
                QByteArray wav;
                if (exitCode == 0) {
                    QFile f(wavPath);
                    if (f.open(QIODevice::ReadOnly))
                        wav = f.readAll();
                }
                proc->deleteLater();
                tmp->deleteLater();
                callback(!wav.isEmpty(), wav);
            });
            proc->start(piperExe, {QStringLiteral("-m"), piperModel,
                                   QStringLiteral("-f"), wavPath,
                                   QStringLiteral("--"), clean});
            return;
        }

        const QString espeakNg = QStandardPaths::findExecutable(QStringLiteral("espeak-ng"));
        const QString espeak = QStandardPaths::findExecutable(QStringLiteral("espeak"));
        const QString exe = !espeakNg.isEmpty() ? espeakNg : espeak;
        if (exe.isEmpty()) {
            tmp->deleteLater();
            callback(false, {});
            return;
        }
        auto *proc = new QProcess(this);
        connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                this, [proc, tmp, wavPath, callback](int exitCode, QProcess::ExitStatus) {
            QByteArray wav;
            if (exitCode == 0) {
                QFile f(wavPath);
                if (f.open(QIODevice::ReadOnly))
                    wav = f.readAll();
            }
            proc->deleteLater();
            tmp->deleteLater();
            callback(!wav.isEmpty(), wav);
        });
        proc->start(exe, {QStringLiteral("-v"), QStringLiteral("en-us+f3"),
                          QStringLiteral("-s"), QStringLiteral("152"),
                          QStringLiteral("-p"), QStringLiteral("52"),
                          QStringLiteral("-a"), QStringLiteral("135"),
                          QStringLiteral("-w"), wavPath,
                          QStringLiteral("--"), clean});
    };

    // Prefer expressive Gemini-like neural voice (`en-US-AvaMultilingualNeural`) when enabled,
    // with instant local Piper (`en_US-amy-medium`) fallback if selected or offline.
    if (m_ttsVoice == QLatin1String("ava") && QFile::exists(edgeExe) && !ffmpeg.isEmpty()) {
        auto *mp3Tmp = new QTemporaryFile(QDir::tempPath() + "/omalexy_ava_XXXXXX.mp3", this);
        auto *wavTmp = new QTemporaryFile(QDir::tempPath() + "/omalexy_ava_XXXXXX.wav", this);
        if (mp3Tmp->open() && wavTmp->open()) {
            const QString mp3Path = mp3Tmp->fileName();
            const QString wavPath = wavTmp->fileName();
            mp3Tmp->close();
            wavTmp->close();

            auto *edgeProc = new QProcess(this);
            connect(edgeProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                    this, [this, edgeProc, mp3Tmp, wavTmp, mp3Path, wavPath, ffmpeg, runPiperOrEspeak, callback](int ec, QProcess::ExitStatus) {
                edgeProc->deleteLater();
                if (ec != 0 || QFileInfo(mp3Path).size() < 256) {
                    mp3Tmp->deleteLater();
                    wavTmp->deleteLater();
                    runPiperOrEspeak();
                    return;
                }
                auto *ffProc = new QProcess(this);
                connect(ffProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
                        this, [ffProc, mp3Tmp, wavTmp, wavPath, runPiperOrEspeak, callback](int fc, QProcess::ExitStatus) {
                    QByteArray wav;
                    if (fc == 0) {
                        QFile f(wavPath);
                        if (f.open(QIODevice::ReadOnly))
                            wav = f.readAll();
                    }
                    ffProc->deleteLater();
                    mp3Tmp->deleteLater();
                    wavTmp->deleteLater();
                    if (!wav.isEmpty())
                        callback(true, wav);
                    else
                        runPiperOrEspeak();
                });
                ffProc->start(ffmpeg, {
                    QStringLiteral("-y"), QStringLiteral("-i"), mp3Path,
                    QStringLiteral("-ar"), QStringLiteral("24000"),
                    QStringLiteral("-ac"), QStringLiteral("1"),
                    QStringLiteral("-af"), QStringLiteral("highpass=f=200,acompressor=threshold=-16dB:ratio=3,loudnorm=I=-13:TP=-1.5"),
                    wavPath
                });
            });
            edgeProc->start(edgeExe, {
                QStringLiteral("--voice"), QStringLiteral("en-US-AvaMultilingualNeural"),
                QStringLiteral("--rate=+5%"),
                QStringLiteral("--text"), clean,
                QStringLiteral("--write-media"), mp3Path
            });
            return;
        }
        mp3Tmp->deleteLater();
        wavTmp->deleteLater();
    }

    runPiperOrEspeak();
}

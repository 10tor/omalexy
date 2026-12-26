#include "phone_fuse.h"

#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QMutexLocker>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QUrl>

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <unistd.h>

#ifdef OMALEXY_HAS_FUSE3
#define FUSE_USE_VERSION 31
#include <fuse3/fuse.h>
#endif

namespace {

constexpr qint64 kStatCacheTtlMs = 2000;
constexpr qint64 kDirCacheTtlMs = 2000;
constexpr qint64 kIoChunkBytes = 512 * 1024;
constexpr qint64 kReadCacheTtlMs = 2000;
constexpr int kMaxReadCacheEntries = 4;

QString defaultFolioBookmarksPath() {
    return QStandardPaths::writableLocation(QStandardPaths::ConfigLocation) + QStringLiteral("/folio/bookmarks.json");
}

QString defaultGtkBookmarksPath() {
    return QStandardPaths::writableLocation(QStandardPaths::ConfigLocation) + QStringLiteral("/gtk-3.0/bookmarks");
}

#ifdef OMALEXY_HAS_FUSE3

PhoneFuse *fuseSelf() {
    struct fuse_context *ctx = fuse_get_context();
    return ctx ? static_cast<PhoneFuse *>(ctx->private_data) : nullptr;
}

void fillStat(const PhoneFuse::Entry &e, struct stat *st) {
    std::memset(st, 0, sizeof(*st));
    st->st_uid = getuid();
    st->st_gid = getgid();
    const qint64 secs = e.mtimeMs > 0 ? (e.mtimeMs / 1000) : QDateTime::currentSecsSinceEpoch();
    const qint64 nsec = e.mtimeMs > 0 ? ((e.mtimeMs % 1000) * 1000000LL) : 0;
    st->st_mtim.tv_sec = secs;
    st->st_mtim.tv_nsec = nsec;
    st->st_atim = st->st_mtim;
    st->st_ctim = st->st_mtim;
    if (e.isDir) {
        st->st_mode = S_IFDIR | 0755;
        st->st_nlink = 2;
        st->st_size = 4096;
    } else {
        st->st_mode = S_IFREG | 0644;
        st->st_nlink = 1;
        st->st_size = std::max<qint64>(0, e.size);
    }
}

int cbGetattr(const char *path, struct stat *stbuf, struct fuse_file_info *) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    PhoneFuse::Entry entry;
    const int rc = self->vfsGetAttr(QString::fromUtf8(path), &entry);
    if (rc != 0)
        return rc;
    fillStat(entry, stbuf);
    return 0;
}

int cbReaddir(const char *path, void *buf, fuse_fill_dir_t filler, off_t,
              struct fuse_file_info *, enum fuse_readdir_flags) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    QVector<PhoneFuse::Entry> entries;
    const int rc = self->vfsReadDir(QString::fromUtf8(path), &entries);
    if (rc != 0)
        return rc;

    filler(buf, ".", nullptr, 0, FUSE_FILL_DIR_PLUS);
    filler(buf, "..", nullptr, 0, FUSE_FILL_DIR_PLUS);
    for (const PhoneFuse::Entry &e : entries) {
        if (e.name.isEmpty() || e.name == QLatin1String(".") || e.name == QLatin1String(".."))
            continue;
        struct stat st;
        fillStat(e, &st);
        const QByteArray utf8Name = e.name.toUtf8();
        filler(buf, utf8Name.constData(), &st, 0, FUSE_FILL_DIR_PLUS);
    }
    return 0;
}

int cbOpen(const char *path, struct fuse_file_info *fi) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    PhoneFuse::Entry entry;
    const int rc = self->vfsGetAttr(QString::fromUtf8(path), &entry);
    if (rc != 0)
        return rc;
    if (entry.isDir)
        return -EISDIR;
    if ((fi->flags & O_TRUNC) != 0) {
        const int trc = self->vfsTruncate(QString::fromUtf8(path), 0);
        if (trc != 0)
            return trc;
    }
    return 0;
}

int cbCreate(const char *path, mode_t, struct fuse_file_info *) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    return self->vfsCreate(QString::fromUtf8(path));
}

int cbRead(const char *path, char *buf, size_t size, off_t offset, struct fuse_file_info *) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    const QString vpath = QString::fromUtf8(path);
    size_t total = 0;
    while (total < size) {
        const qint64 want = std::min<qint64>(kIoChunkBytes, static_cast<qint64>(size - total));
        QByteArray chunk;
        const int rc = self->vfsRead(vpath, static_cast<qint64>(offset) + static_cast<qint64>(total), want, &chunk);
        if (rc != 0)
            return total > 0 ? static_cast<int>(total) : rc;
        if (chunk.isEmpty())
            break;
        const size_t copyLen = std::min<size_t>(static_cast<size_t>(chunk.size()), size - total);
        std::memcpy(buf + total, chunk.constData(), copyLen);
        total += copyLen;
        if (static_cast<qint64>(chunk.size()) < want)
            break;
    }
    return static_cast<int>(total);
}

int cbWrite(const char *path, const char *buf, size_t size, off_t offset, struct fuse_file_info *) {
    PhoneFuse *self = fuseSelf();
    if (!self)
        return -EIO;
    const QString vpath = QString::fromUtf8(path);
    size_t total = 0;
    while (total < size) {
        const qint64 chunkLen = std::min<qint64>(kIoChunkBytes, static_cast<qint64>(size - total));
        const QByteArray payload(buf + total, static_cast<int>(chunkLen));
        qint64 written = 0;
        const int rc = self->vfsWrite(vpath, static_cast<qint64>(offset) + static_cast<qint64>(total),
                                      payload, false, false, &written);
        if (rc != 0)
            return total > 0 ? static_cast<int>(total) : rc;
        if (written < 0 || written > chunkLen)
            return total > 0 ? static_cast<int>(total) : -EIO;
        total += static_cast<size_t>(written);
        if (written < chunkLen)
            break;
    }
    return static_cast<int>(total);
}

int cbTruncate(const char *path, off_t size, struct fuse_file_info *) {
    PhoneFuse *self = fuseSelf();
    return self ? self->vfsTruncate(QString::fromUtf8(path), static_cast<qint64>(size)) : -EIO;
}

int cbMkdir(const char *path, mode_t) {
    PhoneFuse *self = fuseSelf();
    return self ? self->vfsMkdir(QString::fromUtf8(path)) : -EIO;
}

int cbUnlink(const char *path) {
    PhoneFuse *self = fuseSelf();
    return self ? self->vfsUnlink(QString::fromUtf8(path)) : -EIO;
}

int cbRmdir(const char *path) {
    PhoneFuse *self = fuseSelf();
    return self ? self->vfsRmdir(QString::fromUtf8(path)) : -EIO;
}

int cbRename(const char *from, const char *to, unsigned int) {
    PhoneFuse *self = fuseSelf();
    return self ? self->vfsRename(QString::fromUtf8(from), QString::fromUtf8(to)) : -EIO;
}

int cbUtimens(const char *, const struct timespec[2], struct fuse_file_info *) {
    return 0;
}

int cbStatfs(const char *, struct statvfs *stbuf) {
    std::memset(stbuf, 0, sizeof(*stbuf));
    stbuf->f_bsize = 4096;
    stbuf->f_frsize = 4096;
    stbuf->f_namemax = 255;
    // Advertise nominal blocks so file managers don't report 0 bytes free.
    stbuf->f_blocks = 1024ULL * 1024ULL * 16ULL;
    stbuf->f_bfree = 1024ULL * 1024ULL * 8ULL;
    stbuf->f_bavail = stbuf->f_bfree;
    return 0;
}

fuse_operations buildFuseOps() {
    fuse_operations ops{};
    ops.getattr = cbGetattr;
    ops.readdir = cbReaddir;
    ops.open = cbOpen;
    ops.create = cbCreate;
    ops.read = cbRead;
    ops.write = cbWrite;
    ops.truncate = cbTruncate;
    ops.mkdir = cbMkdir;
    ops.unlink = cbUnlink;
    ops.rmdir = cbRmdir;
    ops.rename = cbRename;
    ops.utimens = cbUtimens;
    ops.statfs = cbStatfs;
    return ops;
}

#endif

} // namespace

PhoneFuse::PhoneFuse(RpcFn rpc, QObject *parent)
    : QObject(parent), m_rpc(std::move(rpc)) {}

PhoneFuse::~PhoneFuse() {
    unmount();
}

bool PhoneFuse::isSupported() {
#ifdef OMALEXY_HAS_FUSE3
    return QFileInfo::exists(QStringLiteral("/dev/fuse"));
#else
    return false;
#endif
}

QString PhoneFuse::defaultMountPoint() {
    return QDir::homePath() + QStringLiteral("/Phone");
}

QString PhoneFuse::normalizeVirtualPath(const QString &path) {
    QStringList parts;
    for (const QString &seg : path.split('/', Qt::SkipEmptyParts)) {
        if (seg == QLatin1String(".") || seg == QLatin1String(".."))
            continue;
        parts.append(seg);
    }
    return parts.isEmpty() ? QStringLiteral("/") : (QStringLiteral("/") + parts.join('/'));
}

QString PhoneFuse::parentVirtualPath(const QString &path) {
    const QString norm = normalizeVirtualPath(path);
    if (norm == QLatin1String("/"))
        return QStringLiteral("/");
    const int slash = norm.lastIndexOf('/');
    if (slash <= 0)
        return QStringLiteral("/");
    return norm.left(slash);
}

QString PhoneFuse::mapRemotePath(const QString &virtualPath) {
    const QString norm = normalizeVirtualPath(virtualPath);
    if (norm == QLatin1String("/"))
        return QStringLiteral("/sdcard");
    return QStringLiteral("/sdcard") + norm;
}

QString PhoneFuse::mountPoint() const {
    QMutexLocker lock(&m_stateMutex);
    return m_mountPoint;
}

QString PhoneFuse::deviceLabel() const {
    QMutexLocker lock(&m_stateMutex);
    return m_deviceLabel;
}

void PhoneFuse::invalidateAllCaches() {
    QMutexLocker lock(&m_cacheMutex);
    m_statCache.clear();
    m_dirCache.clear();
    m_readCache.clear();
}

void PhoneFuse::invalidatePath(const QString &virtualPath) {
    const QString norm = normalizeVirtualPath(virtualPath);
    const QString parent = parentVirtualPath(norm);
    QMutexLocker lock(&m_cacheMutex);
    m_statCache.remove(norm);
    m_dirCache.remove(norm);
    m_dirCache.remove(parent);
    m_readCache.remove(norm);
}

void PhoneFuse::cacheStatLocked(const QString &virtualPath, bool exists, const Entry &entry, qint64 ttlMs) {
    constexpr int kMaxStatCacheEntries = 2048;
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    const QString norm = normalizeVirtualPath(virtualPath);
    if (!m_statCache.contains(norm) && m_statCache.size() >= kMaxStatCacheEntries) {
        for (auto it = m_statCache.begin(); it != m_statCache.end();) {
            if (it->expiresAtMs <= now)
                it = m_statCache.erase(it);
            else
                ++it;
        }
        if (m_statCache.size() >= kMaxStatCacheEntries)
            m_statCache.clear();
    }
    CachedStat cs;
    cs.exists = exists;
    cs.entry = entry;
    cs.expiresAtMs = now + ttlMs;
    m_statCache.insert(norm, cs);
}

int PhoneFuse::mapRpcError(const QJsonObject &resp) {
    if (resp.value(QStringLiteral("locked")).toBool()) {
        emit accessLocked();
        return -EACCES;
    }
    const QString err = resp.value(QStringLiteral("error")).toString().toLower();
    if (err.contains(QStringLiteral("not found")) || err.contains(QStringLiteral("no such")))
        return -ENOENT;
    if (err.contains(QStringLiteral("not empty")))
        return -ENOTEMPTY;
    if (err.contains(QStringLiteral("directory")))
        return -EISDIR;
    if (err.contains(QStringLiteral("permission")) || err.contains(QStringLiteral("denied")))
        return -EACCES;
    if (err.contains(QStringLiteral("disconnect")) || err.contains(QStringLiteral("timeout")))
        return -ENOTCONN;
    return -EIO;
}

int PhoneFuse::vfsGetAttr(const QString &virtualPath, Entry *entryOut) {
    const QString norm = normalizeVirtualPath(virtualPath);
    if (norm == QLatin1String("/")) {
        if (entryOut) {
            entryOut->name = QStringLiteral("/");
            entryOut->isDir = true;
            entryOut->size = 0;
            entryOut->mtimeMs = QDateTime::currentMSecsSinceEpoch();
        }
        return 0;
    }

    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    {
        QMutexLocker lock(&m_cacheMutex);
        auto it = m_statCache.constFind(norm);
        if (it != m_statCache.constEnd() && it->expiresAtMs > now) {
            if (!it->exists)
                return -ENOENT;
            if (entryOut)
                *entryOut = it->entry;
            return 0;
        }
    }

    if (!m_rpc)
        return -ENOTCONN;

    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.stat")},
        {QStringLiteral("path"), mapRemotePath(norm)},
    }, 8000);

    if (resp.value(QStringLiteral("locked")).toBool()) {
        emit accessLocked();
        return -EACCES;
    }
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);

    const bool exists = resp.value(QStringLiteral("exists")).toBool();
    Entry e;
    e.name = QFileInfo(norm).fileName();
    e.isDir = resp.value(QStringLiteral("isDir")).toBool();
    e.size = resp.value(QStringLiteral("size")).toVariant().toLongLong();
    e.mtimeMs = resp.value(QStringLiteral("mtimeMs")).toVariant().toLongLong();

    {
        QMutexLocker lock(&m_cacheMutex);
        cacheStatLocked(norm, exists, e, kStatCacheTtlMs);
    }

    if (!exists)
        return -ENOENT;
    if (entryOut)
        *entryOut = e;
    return 0;
}

int PhoneFuse::vfsReadDir(const QString &virtualPath, QVector<Entry> *entriesOut) {
    const QString norm = normalizeVirtualPath(virtualPath);
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    {
        QMutexLocker lock(&m_cacheMutex);
        auto it = m_dirCache.constFind(norm);
        if (it != m_dirCache.constEnd() && it->expiresAtMs > now) {
            if (entriesOut)
                *entriesOut = it->entries;
            return 0;
        }
    }

    if (!m_rpc)
        return -ENOTCONN;

    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.list")},
        {QStringLiteral("path"), mapRemotePath(norm)},
    }, 8000);

    if (resp.value(QStringLiteral("locked")).toBool()) {
        emit accessLocked();
        return -EACCES;
    }
    if (resp.contains(QStringLiteral("ok")) && !resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);

    const QJsonArray arr = resp.value(QStringLiteral("entries")).toArray();
    QVector<Entry> list;
    list.reserve(arr.size());
    {
        QMutexLocker lock(&m_cacheMutex);
        for (const QJsonValue &val : arr) {
            const QJsonObject obj = val.toObject();
            Entry e;
            e.name = obj.value(QStringLiteral("name")).toString();
            e.isDir = obj.value(QStringLiteral("isDir")).toBool();
            e.size = obj.value(QStringLiteral("size")).toVariant().toLongLong();
            e.mtimeMs = obj.value(QStringLiteral("mtimeMs")).toVariant().toLongLong();
            if (e.name.isEmpty() || e.name == QLatin1String(".") || e.name == QLatin1String("..")
                || e.name.contains(QLatin1Char('/')) || e.name.contains(QChar(0))) {
                continue;
            }
            list.append(e);
            const QString childPath = (norm == QLatin1String("/"))
                ? (QStringLiteral("/") + e.name)
                : (norm + QStringLiteral("/") + e.name);
            cacheStatLocked(childPath, true, e, kStatCacheTtlMs);
        }
        constexpr int kMaxDirCacheEntries = 256;
        const qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
        if (!m_dirCache.contains(norm) && m_dirCache.size() >= kMaxDirCacheEntries) {
            for (auto it = m_dirCache.begin(); it != m_dirCache.end();) {
                if (it->expiresAtMs <= nowMs)
                    it = m_dirCache.erase(it);
                else
                    ++it;
            }
            if (m_dirCache.size() >= kMaxDirCacheEntries)
                m_dirCache.clear();
        }
        CachedDir cd;
        cd.entries = list;
        cd.expiresAtMs = nowMs + kDirCacheTtlMs;
        m_dirCache.insert(norm, cd);
    }

    if (entriesOut)
        *entriesOut = list;
    return 0;
}

int PhoneFuse::vfsRead(const QString &virtualPath, qint64 offset, qint64 length, QByteArray *dataOut) {
    if (!m_rpc)
        return -ENOTCONN;
    if (offset < 0 || length < 0)
        return -EINVAL;
    if (length == 0) {
        if (dataOut)
            dataOut->clear();
        return 0;
    }

    const QString norm = normalizeVirtualPath(virtualPath);
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    {
        QMutexLocker lock(&m_cacheMutex);
        const auto it = m_readCache.constFind(norm);
        if (it != m_readCache.constEnd() && it->expiresAtMs > now) {
            const qint64 blockEnd = it->offset + it->data.size();
            if (offset >= it->offset && offset < blockEnd
                && (offset + length <= blockEnd || it->eof)) {
                if (dataOut) {
                    const qint64 rel = offset - it->offset;
                    const qint64 avail = std::min<qint64>(length, blockEnd - offset);
                    *dataOut = it->data.mid(static_cast<qsizetype>(rel), static_cast<qsizetype>(avail));
                }
                return 0;
            }
            if (it->eof && offset == blockEnd) {
                if (dataOut)
                    dataOut->clear();
                return 0;
            }
        }
    }

    // Fetch a full read-ahead block (up to kIoChunkBytes) so sequential smaller
    // kernel FUSE reads (e.g. 128 KiB) hit memory instead of a network RTT.
    const qint64 fetchLen = (length < kIoChunkBytes) ? kIoChunkBytes : length;
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.read")},
        {QStringLiteral("path"), mapRemotePath(norm)},
        {QStringLiteral("offset"), offset},
        {QStringLiteral("length"), fetchLen},
    }, 12000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    const QByteArray full = QByteArray::fromBase64(resp.value(QStringLiteral("dataBase64")).toString().toLatin1());
    const bool eof = resp.value(QStringLiteral("eof")).toBool(full.size() < fetchLen);
    if (fetchLen <= kIoChunkBytes) {
        QMutexLocker lock(&m_cacheMutex);
        const qint64 storeNow = QDateTime::currentMSecsSinceEpoch();
        if (!m_readCache.contains(norm) && m_readCache.size() >= kMaxReadCacheEntries) {
            for (auto it = m_readCache.begin(); it != m_readCache.end();) {
                if (it->expiresAtMs <= storeNow)
                    it = m_readCache.erase(it);
                else
                    ++it;
            }
            if (m_readCache.size() >= kMaxReadCacheEntries)
                m_readCache.erase(m_readCache.begin());
        }
        m_readCache.insert(norm, CachedReadBlock{offset, full, eof, storeNow + kReadCacheTtlMs});
    }
    if (dataOut) {
        const qint64 copyLen = std::min<qint64>(length, full.size());
        *dataOut = (copyLen == full.size()) ? full : full.left(static_cast<qsizetype>(copyLen));
    }
    return 0;
}

int PhoneFuse::vfsWrite(const QString &virtualPath, qint64 offset, const QByteArray &data,
                        bool create, bool truncate, qint64 *writtenOut) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString norm = normalizeVirtualPath(virtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.write")},
        {QStringLiteral("path"), mapRemotePath(norm)},
        {QStringLiteral("offset"), offset},
        {QStringLiteral("dataBase64"), QString::fromLatin1(data.toBase64())},
        {QStringLiteral("create"), create},
        {QStringLiteral("truncate"), truncate},
    }, 12000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    const qint64 written = resp.value(QStringLiteral("written")).toVariant().toLongLong();
    if (written < 0 || written > data.size())
        return -EIO;
    invalidatePath(norm);
    if (writtenOut)
        *writtenOut = written;
    return 0;
}

int PhoneFuse::vfsCreate(const QString &virtualPath) {
    qint64 written = 0;
    return vfsWrite(virtualPath, 0, QByteArray(), true, true, &written);
}

int PhoneFuse::vfsMkdir(const QString &virtualPath) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString norm = normalizeVirtualPath(virtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.mkdir")},
        {QStringLiteral("path"), mapRemotePath(norm)},
    }, 8000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    invalidatePath(norm);
    return 0;
}

int PhoneFuse::vfsUnlink(const QString &virtualPath) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString norm = normalizeVirtualPath(virtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.unlink")},
        {QStringLiteral("path"), mapRemotePath(norm)},
    }, 8000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    invalidatePath(norm);
    return 0;
}

int PhoneFuse::vfsRmdir(const QString &virtualPath) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString norm = normalizeVirtualPath(virtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.rmdir")},
        {QStringLiteral("path"), mapRemotePath(norm)},
    }, 8000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    invalidatePath(norm);
    return 0;
}

int PhoneFuse::vfsRename(const QString &fromVirtualPath, const QString &toVirtualPath) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString fromNorm = normalizeVirtualPath(fromVirtualPath);
    const QString toNorm = normalizeVirtualPath(toVirtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.rename")},
        {QStringLiteral("from"), mapRemotePath(fromNorm)},
        {QStringLiteral("to"), mapRemotePath(toNorm)},
    }, 8000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    invalidatePath(fromNorm);
    invalidatePath(toNorm);
    return 0;
}

int PhoneFuse::vfsTruncate(const QString &virtualPath, qint64 size) {
    if (!m_rpc)
        return -ENOTCONN;
    const QString norm = normalizeVirtualPath(virtualPath);
    const QJsonObject resp = m_rpc(QJsonObject{
        {QStringLiteral("type"), QStringLiteral("fs.truncate")},
        {QStringLiteral("path"), mapRemotePath(norm)},
        {QStringLiteral("size"), size},
    }, 8000);
    if (!resp.value(QStringLiteral("ok")).toBool())
        return mapRpcError(resp);
    invalidatePath(norm);
    return 0;
}

bool PhoneFuse::syncFilesAppBookmarks(const QString &mountPoint, const QString &label, bool present,
                                      const QString &folioBookmarksPath,
                                      const QString &gtkBookmarksPath) {
    if (mountPoint.isEmpty())
        return false;
    const QString targetUri = QUrl::fromLocalFile(QDir::cleanPath(mountPoint)).toString();
    const QString displayLabel = label.trimmed().isEmpty() ? QStringLiteral("Phone") : label.trimmed();
    bool ok = true;

    const QString folioPath = folioBookmarksPath.isEmpty() ? defaultFolioBookmarksPath() : folioBookmarksPath;
    if (!folioPath.isEmpty()) {
        QJsonArray arr;
        QFile in(folioPath);
        if (in.open(QIODevice::ReadOnly)) {
            const QJsonDocument doc = QJsonDocument::fromJson(in.readAll());
            if (doc.isArray())
                arr = doc.array();
        }
        QJsonArray next;
        for (const QJsonValue &v : arr) {
            const QJsonObject o = v.toObject();
            if (o.value(QStringLiteral("uri")).toString() == targetUri)
                continue;
            next.append(o);
        }
        if (present) {
            next.append(QJsonObject{
                {QStringLiteral("label"), displayLabel},
                {QStringLiteral("uri"), targetUri},
            });
        }
        QDir().mkpath(QFileInfo(folioPath).absolutePath());
        QSaveFile out(folioPath);
        if (out.open(QIODevice::WriteOnly)) {
            out.write(QJsonDocument(next).toJson(QJsonDocument::Indented));
            if (!out.commit())
                ok = false;
        } else {
            ok = false;
        }
    }

    const QString gtkPath = gtkBookmarksPath.isEmpty() ? defaultGtkBookmarksPath() : gtkBookmarksPath;
    if (!gtkPath.isEmpty()) {
        QStringList keptLines;
        QFile in(gtkPath);
        if (in.open(QIODevice::ReadOnly)) {
            const QString raw = QString::fromUtf8(in.readAll());
            for (const QString &line : raw.split('\n')) {
                const QString trimmed = line.trimmed();
                if (trimmed.isEmpty())
                    continue;
                if (trimmed == targetUri || trimmed.startsWith(targetUri + QLatin1Char(' ')))
                    continue;
                keptLines << trimmed;
            }
        }
        if (present)
            keptLines << (targetUri + QLatin1Char(' ') + displayLabel);
        QDir().mkpath(QFileInfo(gtkPath).absolutePath());
        QSaveFile out(gtkPath);
        if (out.open(QIODevice::WriteOnly)) {
            const QByteArray payload = keptLines.isEmpty()
                ? QByteArray()
                : (keptLines.join('\n') + QLatin1Char('\n')).toUtf8();
            out.write(payload);
            if (!out.commit())
                ok = false;
        } else {
            ok = false;
        }
    }

    return ok;
}

bool PhoneFuse::mount(const QString &mountPoint, const QString &deviceLabel,
                      bool syncBookmarks, QString *errorOut) {
#ifndef OMALEXY_HAS_FUSE3
    Q_UNUSED(mountPoint)
    Q_UNUSED(deviceLabel)
    Q_UNUSED(syncBookmarks)
    if (errorOut)
        *errorOut = QStringLiteral("FUSE3 support was not compiled in");
    return false;
#else
    if (m_mounted.load())
        return true;

    const QString cleanMount = QDir::cleanPath(mountPoint.isEmpty() ? defaultMountPoint() : mountPoint);
    if (const QString fuser = QStandardPaths::findExecutable(QStringLiteral("fusermount3")); !fuser.isEmpty()) {
        QProcess cleanup;
        cleanup.start(fuser, {QStringLiteral("-u"), QStringLiteral("-z"), QStringLiteral("--"), cleanMount});
        cleanup.waitForFinished(1000);
    }

    if (!QDir().mkpath(cleanMount)) {
        if (errorOut)
            *errorOut = QStringLiteral("Unable to create mount directory: %1").arg(cleanMount);
        return false;
    }

    struct fuse_args args = FUSE_ARGS_INIT(0, nullptr);
    fuse_opt_add_arg(&args, "omalexy");
    fuse_opt_add_arg(&args, "-o");
    fuse_opt_add_arg(&args, "fsname=omalexy,subtype=omalexy,default_permissions");

    static const fuse_operations ops = buildFuseOps();
    struct fuse *f = fuse_new(&args, &ops, sizeof(ops), this);
    fuse_opt_free_args(&args);
    if (!f) {
        if (errorOut)
            *errorOut = QStringLiteral("Failed to initialize FUSE3 filesystem");
        return false;
    }

    const QByteArray mountUtf8 = cleanMount.toUtf8();
    if (fuse_mount(f, mountUtf8.constData()) != 0) {
        fuse_destroy(f);
        if (errorOut)
            *errorOut = QStringLiteral("Failed to mount FUSE3 filesystem at %1").arg(cleanMount);
        return false;
    }

    {
        QMutexLocker lock(&m_stateMutex);
        m_mountPoint = cleanMount;
        m_deviceLabel = deviceLabel.trimmed().isEmpty() ? QStringLiteral("Phone") : deviceLabel.trimmed();
        m_syncBookmarks = syncBookmarks;
        m_fuse = f;
    }
    invalidateAllCaches();
    m_mounted.store(true);

    if (syncBookmarks)
        syncFilesAppBookmarks(cleanMount, m_deviceLabel, true);

    m_thread = std::thread([this, f]() {
        fuse_loop_mt(f, 0);
        m_mounted.store(false);
    });

    emit mountStateChanged(true);
    emit statusMessage(tr("Mounted phone storage at %1").arg(cleanMount), false);
    return true;
#endif
}

void PhoneFuse::unmount() {
#ifdef OMALEXY_HAS_FUSE3
    struct fuse *f = nullptr;
    QString mp;
    bool removeBookmarks = false;
    {
        QMutexLocker lock(&m_stateMutex);
        f = m_fuse;
        mp = m_mountPoint;
        removeBookmarks = m_syncBookmarks;
        m_fuse = nullptr;
    }

    if (f) {
        fuse_exit(f);
        fuse_unmount(f);
        if (m_thread.joinable())
            m_thread.join();
        fuse_destroy(f);
    } else if (m_thread.joinable()) {
        m_thread.join();
    }

    if (!mp.isEmpty()) {
        // Only run the lazy fusermount3 fallback when fuse_unmount(f) did not already run,
        // avoiding a redundant blocking subprocess on normal unmounts and keeping cleanup
        // serialized so a late unmount can never detach a subsequent mount().
        if (!f) {
            if (const QString fuser = QStandardPaths::findExecutable(QStringLiteral("fusermount3")); !fuser.isEmpty()) {
                QProcess p;
                p.start(fuser, {QStringLiteral("-u"), QStringLiteral("-z"), QStringLiteral("--"), mp});
                p.waitForFinished(1000);
            }
        }
        if (removeBookmarks)
            syncFilesAppBookmarks(mp, QString(), false);
    }

    const bool wasMounted = m_mounted.exchange(false);
    invalidateAllCaches();
    if (wasMounted)
        emit mountStateChanged(false);
#endif
}

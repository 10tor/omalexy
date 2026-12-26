#pragma once

#include <QHash>
#include <QJsonObject>
#include <QMutex>
#include <QObject>
#include <QString>
#include <QVector>
#include <atomic>
#include <functional>
#include <memory>
#include <thread>

struct fuse;

class PhoneFuse : public QObject {
    Q_OBJECT

public:
    using RpcFn = std::function<QJsonObject(const QJsonObject &req, int timeoutMs)>;

    struct Entry {
        QString name;
        bool isDir = false;
        qint64 size = 0;
        qint64 mtimeMs = 0;
    };

    explicit PhoneFuse(RpcFn rpc, QObject *parent = nullptr);
    ~PhoneFuse() override;

    static bool isSupported();
    static QString defaultMountPoint();
    static QString mapRemotePath(const QString &virtualPath);

    bool mount(const QString &mountPoint, const QString &deviceLabel = QStringLiteral("Phone"),
               bool syncBookmarks = true, QString *errorOut = nullptr);
    void unmount();
    bool isMounted() const { return m_mounted.load(); }
    QString mountPoint() const;
    QString deviceLabel() const;

    void invalidateAllCaches();
    void invalidatePath(const QString &virtualPath);

    // Virtual filesystem operations (exposed for direct unit testing & FUSE callbacks).
    int vfsGetAttr(const QString &virtualPath, Entry *entryOut);
    int vfsReadDir(const QString &virtualPath, QVector<Entry> *entriesOut);
    int vfsRead(const QString &virtualPath, qint64 offset, qint64 length, QByteArray *dataOut);
    int vfsWrite(const QString &virtualPath, qint64 offset, const QByteArray &data, bool create, bool truncate, qint64 *writtenOut);
    int vfsCreate(const QString &virtualPath);
    int vfsMkdir(const QString &virtualPath);
    int vfsUnlink(const QString &virtualPath);
    int vfsRmdir(const QString &virtualPath);
    int vfsRename(const QString &fromVirtualPath, const QString &toVirtualPath);
    int vfsTruncate(const QString &virtualPath, qint64 size);

    // Sync ~/Phone (or custom mountPoint) into Folio & GTK file-dialog sidebars without disturbing user entries.
    static bool syncFilesAppBookmarks(const QString &mountPoint, const QString &label, bool present,
                                      const QString &folioBookmarksPath = QString(),
                                      const QString &gtkBookmarksPath = QString());

signals:
    void mountStateChanged(bool mounted);
    void accessLocked();
    void statusMessage(const QString &message, bool isError);

private:
    struct CachedStat {
        bool exists = false;
        Entry entry;
        qint64 expiresAtMs = 0;
    };

    struct CachedDir {
        QVector<Entry> entries;
        qint64 expiresAtMs = 0;
    };

    struct CachedReadBlock {
        qint64 offset = 0;
        QByteArray data;
        bool eof = false;
        qint64 expiresAtMs = 0;
    };

    static QString normalizeVirtualPath(const QString &path);
    static QString parentVirtualPath(const QString &path);
    int mapRpcError(const QJsonObject &resp);
    void cacheStatLocked(const QString &virtualPath, bool exists, const Entry &entry, qint64 ttlMs);

    RpcFn m_rpc;
    mutable QMutex m_stateMutex;
    QString m_mountPoint;
    QString m_deviceLabel;
    bool m_syncBookmarks = true;
    std::atomic<bool> m_mounted{false};

    QMutex m_cacheMutex;
    QHash<QString, CachedStat> m_statCache;
    QHash<QString, CachedDir> m_dirCache;
    QHash<QString, CachedReadBlock> m_readCache;

    struct fuse *m_fuse = nullptr;
    std::thread m_thread;
};

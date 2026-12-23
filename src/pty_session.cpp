#include "pty_session.h"

#include <QDir>
#include <QList>
#include <cerrno>
#include <csignal>
#include <fcntl.h>
#include <pty.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <unistd.h>

PtySession::PtySession(QString sessionId, QObject *parent)
    : QObject(parent), m_sessionId(std::move(sessionId)) {}

PtySession::~PtySession() {
    stop();
}

bool PtySession::start(int cols,
                       int rows,
                       const QString &workingDir,
                       const QString &program,
                       const QStringList &arguments) {
    if (isRunning())
        return true;

    struct winsize ws{};
    ws.ws_col = static_cast<unsigned short>(qBound(20, cols, 500));
    ws.ws_row = static_cast<unsigned short>(qBound(5, rows, 200));

    int masterFd = -1;
    const pid_t pid = forkpty(&masterFd, nullptr, nullptr, &ws);
    if (pid < 0)
        return false;

    if (pid == 0) {
        const QString dir = workingDir.isEmpty() ? QDir::homePath() : workingDir;
        if (!dir.isEmpty())
            (void)::chdir(dir.toUtf8().constData());

        setenv("TERM", "xterm-256color", 1);
        setenv("COLORTERM", "truecolor", 1);
        // Never inherit an outer Herdr pane context into a fresh remote PTY.
        unsetenv("HERDR_ENV");
        unsetenv("HERDR_WORKSPACE_ID");
        unsetenv("HERDR_TAB_ID");
        unsetenv("HERDR_PANE_ID");
        unsetenv("HERDR_SESSION_ID");

        if (!program.isEmpty()) {
            QList<QByteArray> rawArgs;
            rawArgs.reserve(arguments.size() + 1);
            rawArgs.append(program.toUtf8());
            for (const QString &arg : arguments)
                rawArgs.append(arg.toUtf8());
            QList<char *> argv;
            argv.reserve(rawArgs.size() + 1);
            for (QByteArray &item : rawArgs)
                argv.append(item.data());
            argv.append(nullptr);
            execvp(argv.first(), argv.data());
            _exit(127);
        }

        QByteArray shell = qgetenv("SHELL");
        if (shell.isEmpty())
            shell = "/bin/bash";

        char *argv[] = {shell.data(), nullptr};
        execvp(shell.constData(), argv);
        _exit(127);
    }

    m_masterFd = masterFd;
    m_childPid = pid;
    const int flags = fcntl(m_masterFd, F_GETFL, 0);
    if (flags >= 0)
        fcntl(m_masterFd, F_SETFL, flags | O_NONBLOCK);

    m_notifier = new QSocketNotifier(m_masterFd, QSocketNotifier::Read, this);
    connect(m_notifier, &QSocketNotifier::activated, this, &PtySession::readFromPty);
    return true;
}

void PtySession::writeInput(const QByteArray &data) {
    if (m_masterFd < 0 || data.isEmpty())
        return;

    qsizetype offset = 0;
    while (offset < data.size()) {
        const ssize_t written = ::write(m_masterFd, data.constData() + offset,
                                        static_cast<size_t>(data.size() - offset));
        if (written > 0) {
            offset += written;
        } else if (errno == EINTR) {
            continue;
        } else {
            break;
        }
    }
}

void PtySession::resize(int cols, int rows) {
    if (m_masterFd < 0)
        return;
    struct winsize ws{};
    ws.ws_col = static_cast<unsigned short>(qBound(20, cols, 500));
    ws.ws_row = static_cast<unsigned short>(qBound(5, rows, 200));
    ioctl(m_masterFd, TIOCSWINSZ, &ws);
}

void PtySession::stop() {
    cleanupChild(true);
}

void PtySession::readFromPty() {
    if (m_masterFd < 0)
        return;

    char buf[8192];
    QByteArray out;
    while (true) {
        const ssize_t n = ::read(m_masterFd, buf, sizeof(buf));
        if (n > 0) {
            out.append(buf, static_cast<int>(n));
            if (out.size() >= 65536)
                break;
        } else if (n == 0) {
            if (!out.isEmpty())
                emit outputReady(m_sessionId, out);
            cleanupChild(false);
            return;
        } else {
            if (errno == EAGAIN || errno == EWOULDBLOCK)
                break;
            if (!out.isEmpty())
                emit outputReady(m_sessionId, out);
            cleanupChild(false);
            return;
        }
    }

    if (!out.isEmpty())
        emit outputReady(m_sessionId, out);
}

void PtySession::cleanupChild(bool sendSignal) {
    if (m_notifier) {
        m_notifier->setEnabled(false);
        m_notifier->deleteLater();
        m_notifier = nullptr;
    }
    if (m_masterFd >= 0) {
        ::close(m_masterFd);
        m_masterFd = -1;
    }

    if (m_childPid > 0) {
        const pid_t pid = static_cast<pid_t>(m_childPid);
        if (sendSignal)
            ::kill(pid, SIGHUP);

        int status = 0;
        const pid_t waited = waitpid(pid, &status, sendSignal ? WNOHANG : 0);
        if (waited == 0 && sendSignal) {
            ::kill(pid, SIGKILL);
            waitpid(pid, &status, 0);
        }
        m_childPid = -1;
        const int code = WIFEXITED(status) ? WEXITSTATUS(status) : -1;
        emit exited(m_sessionId, code);
    }
}

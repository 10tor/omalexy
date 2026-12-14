#include "wayland_input.h"

#include <QDateTime>
#include <QProcess>
#include <QStandardPaths>
#include <cstring>
#include <linux/input-event-codes.h>
#include <wayland-client.h>

namespace {

extern const struct wl_interface zwlr_virtual_pointer_v1_interface;

const struct wl_interface *kManagerCreateTypes[] = {nullptr, &zwlr_virtual_pointer_v1_interface};
const struct wl_interface *kEmptyTypes[] = {nullptr, nullptr, nullptr, nullptr, nullptr};

const struct wl_message kManagerRequests[] = {
    {"create_virtual_pointer", "?on", kManagerCreateTypes},
    {"destroy", "1", kEmptyTypes},
};

const struct wl_interface zwlr_virtual_pointer_manager_v1_interface = {
    "zwlr_virtual_pointer_manager_v1", 2, 2, kManagerRequests, 0, nullptr,
};

const struct wl_message kPointerRequests[] = {
    {"motion", "uff", kEmptyTypes},
    {"motion_absolute", "uuuuu", kEmptyTypes},
    {"button", "uuu", kEmptyTypes},
    {"axis", "uuf", kEmptyTypes},
    {"frame", "", kEmptyTypes},
    {"axis_source", "u", kEmptyTypes},
    {"axis_stop", "uu", kEmptyTypes},
    {"axis_discrete", "uufi", kEmptyTypes},
    {"destroy", "1", kEmptyTypes},
};

const struct wl_interface zwlr_virtual_pointer_v1_interface = {
    "zwlr_virtual_pointer_v1", 2, 9, kPointerRequests, 0, nullptr,
};

const struct wl_registry_listener kRegistryListener = {
    nullptr, // filled in ensureConnected via static member callbacks
    nullptr,
};

uint32_t buttonCode(const QString &name) {
    const QString lower = name.toLower();
    if (lower == QLatin1String("right"))
        return BTN_RIGHT;
    if (lower == QLatin1String("middle"))
        return BTN_MIDDLE;
    return BTN_LEFT;
}

QString cachedWtypePath() {
    static QString cached;
    if (cached.isEmpty())
        cached = QStandardPaths::findExecutable("wtype");
    return cached;
}

QString mapWtypeKey(const QString &keyName) {
    static const QHash<QString, QString> kKeys = {
        {"enter", "Return"},
        {"return", "Return"},
        {"backspace", "BackSpace"},
        {"tab", "Tab"},
        {"esc", "Escape"},
        {"escape", "Escape"},
        {"space", "space"},
        {"up", "Up"},
        {"down", "Down"},
        {"left", "Left"},
        {"right", "Right"},
        {"home", "Home"},
        {"end", "End"},
        {"pageup", "Prior"},
        {"pagedown", "Next"},
        {"delete", "Delete"},
        {"del", "Delete"},
        {"insert", "Insert"},
        {"ins", "Insert"},
        {"print", "Print"},
        {"prtsc", "Print"},
        {"caps", "Caps_Lock"},
        {"capslock", "Caps_Lock"},
        {"super", "Super_L"},
        {"f1", "F1"},
        {"f2", "F2"},
        {"f3", "F3"},
        {"f4", "F4"},
        {"f5", "F5"},
        {"f6", "F6"},
        {"f7", "F7"},
        {"f8", "F8"},
        {"f9", "F9"},
        {"f10", "F10"},
        {"f11", "F11"},
        {"f12", "F12"},
        {"-", "minus"},
        {"minus", "minus"},
        {"=", "equal"},
        {"equal", "equal"},
        {",", "comma"},
        {"comma", "comma"},
        {".", "period"},
        {"period", "period"},
        {"/", "slash"},
        {"slash", "slash"},
        {"\\", "backslash"},
        {"backslash", "backslash"},
        {";", "semicolon"},
        {"semicolon", "semicolon"},
        {"'", "apostrophe"},
        {"apostrophe", "apostrophe"},
        {"[", "bracketleft"},
        {"bracketleft", "bracketleft"},
        {"]", "bracketright"},
        {"bracketright", "bracketright"},
        {"`", "grave"},
        {"grave", "grave"},
    };
    const QString lower = keyName.toLower();
    return kKeys.value(lower, keyName);
}

} // namespace

WaylandInput::WaylandInput(QObject *parent) : QObject(parent) {}

WaylandInput::~WaylandInput() {
    if (m_pointer)
        wl_proxy_destroy(m_pointer);
    if (m_manager)
        wl_proxy_destroy(m_manager);
    if (m_seat)
        wl_proxy_destroy(m_seat);
    if (m_registry)
        wl_registry_destroy(m_registry);
    if (m_display)
        wl_display_disconnect(m_display);
}

void WaylandInput::registryGlobal(void *data, struct wl_registry *registry,
                                  uint32_t name, const char *interface, uint32_t version) {
    auto *self = static_cast<WaylandInput *>(data);
    if (std::strcmp(interface, "wl_seat") == 0 && !self->m_seat) {
        self->m_seat = static_cast<struct wl_proxy *>(
            wl_registry_bind(registry, name, &wl_seat_interface, 1));
    } else if (std::strcmp(interface, "zwlr_virtual_pointer_manager_v1") == 0 && !self->m_manager) {
        const uint32_t ver = qMin<uint32_t>(version, 2);
        self->m_manager = static_cast<struct wl_proxy *>(
            wl_registry_bind(registry, name, &zwlr_virtual_pointer_manager_v1_interface, ver));
    }
}

void WaylandInput::registryGlobalRemove(void *, struct wl_registry *, uint32_t) {}

bool WaylandInput::ensureConnected() {
    if (m_pointer)
        return true;
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return false;

    if (!m_display) {
        m_display = wl_display_connect(nullptr);
        if (!m_display)
            return false;
    }

    if (!m_registry) {
        m_registry = wl_display_get_registry(m_display);
        static const struct wl_registry_listener listener = {
            &WaylandInput::registryGlobal,
            &WaylandInput::registryGlobalRemove,
        };
        wl_registry_add_listener(m_registry, &listener, this);
        wl_display_roundtrip(m_display);
    }

    if (!m_manager)
        return false;

    if (!m_pointer) {
        m_pointer = wl_proxy_marshal_flags(
            m_manager, 0, &zwlr_virtual_pointer_v1_interface,
            wl_proxy_get_version(m_manager), 0, m_seat, nullptr);
        wl_display_flush(m_display);
    }
    return m_pointer != nullptr;
}

uint32_t WaylandInput::timestampMs() const {
    return static_cast<uint32_t>(QDateTime::currentMSecsSinceEpoch() & 0xffffffffU);
}

void WaylandInput::movePointer(double dx, double dy) {
    if (!ensureConnected())
        return;
    wl_proxy_marshal_flags(m_pointer, 0, nullptr, wl_proxy_get_version(m_pointer), 0,
                           timestampMs(), wl_fixed_from_double(dx), wl_fixed_from_double(dy));
    wl_proxy_marshal_flags(m_pointer, 4, nullptr, wl_proxy_get_version(m_pointer), 0);
    wl_display_flush(m_display);
}

void WaylandInput::movePointerAbsolute(double normX, double normY, int xExtent, int yExtent) {
    if (!ensureConnected())
        return;
    const uint32_t extX = static_cast<uint32_t>(qMax(1, xExtent));
    const uint32_t extY = static_cast<uint32_t>(qMax(1, yExtent));
    const uint32_t px = static_cast<uint32_t>(qBound(0.0, normX, 1.0) * extX);
    const uint32_t py = static_cast<uint32_t>(qBound(0.0, normY, 1.0) * extY);
    wl_proxy_marshal_flags(m_pointer, 1, nullptr, wl_proxy_get_version(m_pointer), 0,
                           timestampMs(), px, py, extX, extY);
    wl_proxy_marshal_flags(m_pointer, 4, nullptr, wl_proxy_get_version(m_pointer), 0);
    wl_display_flush(m_display);
}

void WaylandInput::clickButton(const QString &buttonName, bool down, bool up) {
    if (!ensureConnected())
        return;
    const uint32_t btn = buttonCode(buttonName);
    const uint32_t t = timestampMs();
    if (down) {
        wl_proxy_marshal_flags(m_pointer, 2, nullptr, wl_proxy_get_version(m_pointer), 0,
                               t, btn, 1U);
        wl_proxy_marshal_flags(m_pointer, 4, nullptr, wl_proxy_get_version(m_pointer), 0);
    }
    if (up) {
        wl_proxy_marshal_flags(m_pointer, 2, nullptr, wl_proxy_get_version(m_pointer), 0,
                               t + 1, btn, 0U);
        wl_proxy_marshal_flags(m_pointer, 4, nullptr, wl_proxy_get_version(m_pointer), 0);
    }
    wl_display_flush(m_display);
}

void WaylandInput::scroll(double dx, double dy) {
    if (!ensureConnected())
        return;
    const uint32_t t = timestampMs();
    if (qAbs(dy) > 0.01) {
        wl_proxy_marshal_flags(m_pointer, 3, nullptr, wl_proxy_get_version(m_pointer), 0,
                               t, 0U, wl_fixed_from_double(dy));
    }
    if (qAbs(dx) > 0.01) {
        wl_proxy_marshal_flags(m_pointer, 3, nullptr, wl_proxy_get_version(m_pointer), 0,
                               t, 1U, wl_fixed_from_double(dx));
    }
    wl_proxy_marshal_flags(m_pointer, 4, nullptr, wl_proxy_get_version(m_pointer), 0);
    wl_display_flush(m_display);
}

void WaylandInput::sendText(const QString &text) {
    if (text.isEmpty())
        return;
    const QString &wtype = cachedWtypePath();
    if (wtype.isEmpty())
        return;
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            proc, &QObject::deleteLater);
    // Read UTF-8 text from stdin (`-`) so leading dashes, spaces, and symbols
    // are never interpreted as CLI flags.
    proc->start(wtype, {"-"});
    if (proc->waitForStarted(200)) {
        proc->write(text.toUtf8());
        proc->closeWriteChannel();
    } else {
        proc->deleteLater();
    }
}

void WaylandInput::sendKey(const QString &keyName, const QStringList &modifiers) {
    const QString &wtype = cachedWtypePath();
    if (wtype.isEmpty() || keyName.isEmpty())
        return;

    QStringList args;
    for (const QString &mod : modifiers) {
        const QString lower = mod.toLower();
        if (lower == QLatin1String("ctrl"))
            args << "-M" << "ctrl";
        else if (lower == QLatin1String("alt"))
            args << "-M" << "alt";
        else if (lower == QLatin1String("shift"))
            args << "-M" << "shift";
        else if (lower == QLatin1String("super") || lower == QLatin1String("logo"))
            args << "-M" << "logo";
    }
    args << "-k" << mapWtypeKey(keyName);
    for (const QString &mod : modifiers) {
        const QString lower = mod.toLower();
        if (lower == QLatin1String("ctrl"))
            args << "-m" << "ctrl";
        else if (lower == QLatin1String("alt"))
            args << "-m" << "alt";
        else if (lower == QLatin1String("shift"))
            args << "-m" << "shift";
        else if (lower == QLatin1String("super") || lower == QLatin1String("logo"))
            args << "-m" << "logo";
    }
    QProcess::startDetached(wtype, args);
}

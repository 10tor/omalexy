#include "wayland_input.h"

#include <QDateTime>
#include <QProcess>
#include <QStandardPaths>
#include <cstring>
#include <linux/input-event-codes.h>
#include <sys/mman.h>
#include <unistd.h>
#include <wayland-client.h>
#include <xkbcommon/xkbcommon.h>

namespace {

extern const struct wl_interface zwlr_virtual_pointer_v1_interface;
extern const struct wl_interface zwp_virtual_keyboard_v1_interface;

const struct wl_interface *kManagerCreateTypes[] = {nullptr, &zwlr_virtual_pointer_v1_interface};
const struct wl_interface *kKbdManagerCreateTypes[] = {&wl_seat_interface, &zwp_virtual_keyboard_v1_interface};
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

const struct wl_message kKbdManagerRequests[] = {
    {"create_virtual_keyboard", "on", kKbdManagerCreateTypes},
};

const struct wl_interface zwp_virtual_keyboard_manager_v1_interface = {
    "zwp_virtual_keyboard_manager_v1", 1, 1, kKbdManagerRequests, 0, nullptr,
};

const struct wl_message kKeyboardRequests[] = {
    {"keymap", "uhu", kEmptyTypes},
    {"key", "uuu", kEmptyTypes},
    {"modifiers", "uuuu", kEmptyTypes},
    {"destroy", "1", kEmptyTypes},
};

const struct wl_interface zwp_virtual_keyboard_v1_interface = {
    "zwp_virtual_keyboard_v1", 1, 4, kKeyboardRequests, 0, nullptr,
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
    releaseAllKeys();
    if (m_keyboard)
        wl_proxy_destroy(m_keyboard);
    if (m_kbdManager)
        wl_proxy_destroy(m_kbdManager);
    if (m_xkbState)
        xkb_state_unref(m_xkbState);
    if (m_xkbKeymap)
        xkb_keymap_unref(m_xkbKeymap);
    if (m_xkbContext)
        xkb_context_unref(m_xkbContext);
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
    } else if (std::strcmp(interface, "zwp_virtual_keyboard_manager_v1") == 0 && !self->m_kbdManager) {
        self->m_kbdManager = static_cast<struct wl_proxy *>(
            wl_registry_bind(registry, name, &zwp_virtual_keyboard_manager_v1_interface, 1));
    }
}

void WaylandInput::registryGlobalRemove(void *, struct wl_registry *, uint32_t) {}

bool WaylandInput::ensureConnected() {
    if (m_pointer && m_keyboard)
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

    if (m_manager && !m_pointer) {
        m_pointer = wl_proxy_marshal_flags(
            m_manager, 0, &zwlr_virtual_pointer_v1_interface,
            wl_proxy_get_version(m_manager), 0, m_seat, nullptr);
        wl_display_flush(m_display);
    }
    ensureVirtualKeyboard();
    return m_pointer != nullptr;
}

bool WaylandInput::ensureVirtualKeyboard() {
    if (m_keyboard && m_xkbState)
        return true;
    if (!m_display || !m_kbdManager || !m_seat)
        return false;

    if (!m_xkbContext)
        m_xkbContext = xkb_context_new(XKB_CONTEXT_NO_FLAGS);
    if (m_xkbContext && !m_xkbKeymap) {
        m_xkbKeymap = xkb_keymap_new_from_names(m_xkbContext, nullptr, XKB_KEYMAP_COMPILE_NO_FLAGS);
        m_keymapCache.clear();
    }
    if (m_xkbKeymap && !m_xkbState)
        m_xkbState = xkb_state_new(m_xkbKeymap);
    if (!m_xkbKeymap || !m_xkbState)
        return false;

    char *keymapStr = xkb_keymap_get_as_string(m_xkbKeymap, XKB_KEYMAP_FORMAT_TEXT_V1);
    if (!keymapStr)
        return false;
    const size_t len = std::strlen(keymapStr) + 1;
    const int fd = memfd_create("omalexy-keymap", MFD_CLOEXEC);
    if (fd < 0) {
        std::free(keymapStr);
        return false;
    }
    size_t written = 0;
    while (written < len) {
        const ssize_t n = ::write(fd, keymapStr + written, len - written);
        if (n <= 0) {
            ::close(fd);
            std::free(keymapStr);
            return false;
        }
        written += static_cast<size_t>(n);
    }
    std::free(keymapStr);
    ::lseek(fd, 0, SEEK_SET);

    m_keyboard = wl_proxy_marshal_flags(
        m_kbdManager, 0, &zwp_virtual_keyboard_v1_interface,
        wl_proxy_get_version(m_kbdManager), 0, m_seat, nullptr);
    if (!m_keyboard) {
        ::close(fd);
        return false;
    }

    // WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1 = 1
    wl_proxy_marshal_flags(m_keyboard, 0, nullptr, wl_proxy_get_version(m_keyboard), 0,
                           1U, fd, static_cast<uint32_t>(len));
    ::close(fd);
    m_modsValid = false;
    wl_display_flush(m_display);
    return true;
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

bool WaylandInput::findKeycodeForKeySym(uint32_t sym, uint32_t *evdevOut, bool *needsShift) const {
    if (!m_xkbKeymap || sym == 0)
        return false;
    auto it = m_keymapCache.constFind(sym);
    if (it != m_keymapCache.constEnd()) {
        if (!it->found)
            return false;
        *evdevOut = it->evdev;
        *needsShift = it->needsShift;
        return true;
    }
    const int minKey = xkb_keymap_min_keycode(m_xkbKeymap);
    const int maxKey = xkb_keymap_max_keycode(m_xkbKeymap);
    for (int key = minKey; key <= maxKey; ++key) {
        const int levels = qMin<int>(static_cast<int>(xkb_keymap_num_levels_for_key(m_xkbKeymap, key, 0)), 2);
        for (int level = 0; level < levels; ++level) {
            const xkb_keysym_t *syms = nullptr;
            const int count = xkb_keymap_key_get_syms_by_level(m_xkbKeymap, key, 0, level, &syms);
            if (count > 0 && syms && static_cast<uint32_t>(syms[0]) == sym) {
                if (key <= 8) {
                    m_keymapCache.insert(sym, KeyMapping{0, false, false});
                    return false;
                }
                const KeyMapping mapping{static_cast<uint32_t>(key - 8), level == 1, true};
                m_keymapCache.insert(sym, mapping);
                *evdevOut = mapping.evdev;
                *needsShift = mapping.needsShift;
                return true;
            }
        }
    }
    m_keymapCache.insert(sym, KeyMapping{0, false, false});
    return false;
}

bool WaylandInput::sendKeyWithVirtualKeyboard(const QString &keyName, const QStringList &modifiers) {
    ensureConnected();
    if (!ensureVirtualKeyboard())
        return false;

    const QString mapped = mapWtypeKey(keyName);
    uint32_t sym = 0;
    if (keyName.size() == 1) {
        const ushort code = keyName[0].unicode();
        if (code >= 0x20 && code <= 0x7e)
            sym = code;
    }
    if (sym == 0)
        sym = static_cast<uint32_t>(xkb_keysym_from_name(mapped.toUtf8().constData(), XKB_KEYSYM_NO_FLAGS));
    if (sym == 0 || sym == XKB_KEY_NoSymbol)
        return false;

    uint32_t keycode = 0;
    bool needsShift = false;
    if (!findKeycodeForKeySym(sym, &keycode, &needsShift))
        return false;

    QList<uint32_t> pressed;
    auto press = [&](uint32_t code) {
        if (m_pressedKeys.contains(code) || pressed.contains(code))
            return;
        sendRawKeyInternal(code, true, false);
        pressed.append(code);
    };
    for (const QString &mod : modifiers) {
        const QString lower = mod.trimmed().toLower();
        if (lower == QLatin1String("ctrl"))
            press(29);
        else if (lower == QLatin1String("alt"))
            press(56);
        else if (lower == QLatin1String("shift"))
            press(42);
        else if (lower == QLatin1String("super") || lower == QLatin1String("logo"))
            press(125);
    }
    if (needsShift)
        press(42);
    sendRawKeyInternal(keycode, true, false);
    sendRawKeyInternal(keycode, false, false);
    for (int i = pressed.size() - 1; i >= 0; --i)
        sendRawKeyInternal(pressed.at(i), false, false);
    wl_display_flush(m_display);
    return true;
}

bool WaylandInput::sendTextWithVirtualKeyboard(const QString &text) {
    ensureConnected();
    if (!ensureVirtualKeyboard())
        return false;

    struct KeyAction {
        uint32_t keycode;
        bool shift;
    };
    QList<KeyAction> actions;
    actions.reserve(text.size());
    for (const QChar ch : text) {
        uint32_t sym = 0;
        const ushort code = ch.unicode();
        if (ch == QLatin1Char('\n') || ch == QLatin1Char('\r'))
            sym = XKB_KEY_Return;
        else if (ch == QLatin1Char('\t'))
            sym = XKB_KEY_Tab;
        else if (code >= 0x20 && code <= 0x7e)
            sym = code;
        else
            return false;

        uint32_t keycode = 0;
        bool shift = false;
        if (!findKeycodeForKeySym(sym, &keycode, &shift))
            return false;
        actions.append({keycode, shift});
    }

    const bool shiftAlreadyHeld = m_pressedKeys.contains(42);
    for (const KeyAction &action : actions) {
        const bool toggleShift = action.shift && !shiftAlreadyHeld;
        if (toggleShift)
            sendRawKeyInternal(42, true, false);
        sendRawKeyInternal(action.keycode, true, false);
        sendRawKeyInternal(action.keycode, false, false);
        if (toggleShift)
            sendRawKeyInternal(42, false, false);
    }
    wl_display_flush(m_display);
    return true;
}

void WaylandInput::sendText(const QString &text) {
    if (text.isEmpty())
        return;
    if (sendTextWithVirtualKeyboard(text))
        return;
    const QString &wtype = cachedWtypePath();
    if (wtype.isEmpty())
        return;
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            proc, &QObject::deleteLater);
    connect(proc, &QProcess::errorOccurred, proc, [proc](QProcess::ProcessError error) {
        if (error == QProcess::FailedToStart)
            proc->deleteLater();
    });
    // Write from the started() signal instead of blocking the GUI thread in
    // waitForStarted(), which used to stall remote typing for every chunk.
    connect(proc, &QProcess::started, proc, [proc, text]() {
        // Read UTF-8 text from stdin (`-`) so leading dashes, spaces, and symbols
        // are never interpreted as CLI flags.
        proc->write(text.toUtf8());
        proc->closeWriteChannel();
    });
    proc->start(wtype, {"-"});
}

void WaylandInput::sendKey(const QString &keyName, const QStringList &modifiers) {
    if (keyName.isEmpty())
        return;
    if (sendKeyWithVirtualKeyboard(keyName, modifiers))
        return;
    const QString &wtype = cachedWtypePath();
    if (wtype.isEmpty())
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
    const QString mappedKey = mapWtypeKey(keyName);
    if (mappedKey.isEmpty() || mappedKey.startsWith(QLatin1Char('-')))
        return;
    args << "-k" << mappedKey;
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

void WaylandInput::sendRawKey(uint32_t evdevKeycode, bool pressed) {
    sendRawKeyInternal(evdevKeycode, pressed, true);
}

void WaylandInput::sendRawKeyInternal(uint32_t evdevKeycode, bool pressed, bool flush) {
    if (evdevKeycode == 0 || evdevKeycode > 767)
        return;
    ensureConnected();
    if (!ensureVirtualKeyboard())
        return;

    if (pressed)
        m_pressedKeys.insert(evdevKeycode);
    else
        m_pressedKeys.remove(evdevKeycode);

    const uint32_t ver = wl_proxy_get_version(m_keyboard);
    wl_proxy_marshal_flags(m_keyboard, 1, nullptr, ver, 0,
                           timestampMs(), evdevKeycode, pressed ? 1U : 0U);

    xkb_state_update_key(m_xkbState, evdevKeycode + 8, pressed ? XKB_KEY_DOWN : XKB_KEY_UP);
    const uint32_t depressed = xkb_state_serialize_mods(m_xkbState, XKB_STATE_MODS_DEPRESSED);
    const uint32_t latched = xkb_state_serialize_mods(m_xkbState, XKB_STATE_MODS_LATCHED);
    const uint32_t locked = xkb_state_serialize_mods(m_xkbState, XKB_STATE_MODS_LOCKED);
    const uint32_t group = xkb_state_serialize_layout(m_xkbState, XKB_STATE_LAYOUT_EFFECTIVE);
    if (!m_modsValid || depressed != m_lastDepressed || latched != m_lastLatched
        || locked != m_lastLocked || group != m_lastGroup) {
        wl_proxy_marshal_flags(m_keyboard, 2, nullptr, ver, 0,
                               depressed, latched, locked, group);
        m_lastDepressed = depressed;
        m_lastLatched = latched;
        m_lastLocked = locked;
        m_lastGroup = group;
        m_modsValid = true;
    }
    if (flush)
        wl_display_flush(m_display);
}

void WaylandInput::releaseAllKeys() {
    if (m_pressedKeys.isEmpty() || !m_keyboard || !m_xkbState)
        return;
    const QList<uint32_t> held = m_pressedKeys.values();
    for (uint32_t code : held)
        sendRawKeyInternal(code, false, false);
    wl_display_flush(m_display);
}

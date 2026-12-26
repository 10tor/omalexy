#pragma once

#include <QHash>
#include <QObject>
#include <QSet>
#include <QString>
#include <cstdint>

struct wl_display;
struct wl_registry;
struct wl_proxy;
struct xkb_context;
struct xkb_keymap;
struct xkb_state;

// Injects Wayland pointer movement/clicks/scroll via zwlr_virtual_pointer_manager_v1
// and real-time key down/up events via zwp_virtual_keyboard_manager_v1 on Hyprland
// (with wtype fallback for Unicode text) without requiring root or uinput.
class WaylandInput : public QObject {
    Q_OBJECT

public:
    explicit WaylandInput(QObject *parent = nullptr);
    ~WaylandInput() override;

    bool isPointerReady() const { return m_pointer != nullptr; }
    bool isKeyboardReady() const { return m_keyboard != nullptr; }
    bool ensureConnected();

    void movePointer(double dx, double dy);
    void movePointerAbsolute(double normX, double normY, int xExtent = 10000, int yExtent = 10000);
    void clickButton(const QString &buttonName, bool down, bool up);
    void scroll(double dx, double dy);
    void sendText(const QString &text);
    void sendKey(const QString &keyName, const QStringList &modifiers = {});
    void sendRawKey(uint32_t evdevKeycode, bool pressed);
    void releaseAllKeys();

private:
    struct KeyMapping {
        uint32_t evdev = 0;
        bool needsShift = false;
        bool found = false;
    };

    bool ensureVirtualKeyboard();
    bool findKeycodeForKeySym(uint32_t sym, uint32_t *evdevOut, bool *needsShift) const;
    bool sendKeyWithVirtualKeyboard(const QString &keyName, const QStringList &modifiers);
    bool sendTextWithVirtualKeyboard(const QString &text);
    void sendRawKeyInternal(uint32_t evdevKeycode, bool pressed, bool flush);
    static void registryGlobal(void *data, struct wl_registry *registry,
                               uint32_t name, const char *interface, uint32_t version);
    static void registryGlobalRemove(void *data, struct wl_registry *registry, uint32_t name);
    uint32_t timestampMs() const;

    struct wl_display *m_display = nullptr;
    struct wl_registry *m_registry = nullptr;
    struct wl_proxy *m_seat = nullptr;
    struct wl_proxy *m_manager = nullptr;
    struct wl_proxy *m_pointer = nullptr;
    struct wl_proxy *m_kbdManager = nullptr;
    struct wl_proxy *m_keyboard = nullptr;
    struct xkb_context *m_xkbContext = nullptr;
    struct xkb_keymap *m_xkbKeymap = nullptr;
    struct xkb_state *m_xkbState = nullptr;
    mutable QHash<uint32_t, KeyMapping> m_keymapCache;
    QSet<uint32_t> m_pressedKeys;
    bool m_modsValid = false;
    uint32_t m_lastDepressed = 0;
    uint32_t m_lastLatched = 0;
    uint32_t m_lastLocked = 0;
    uint32_t m_lastGroup = 0;
};

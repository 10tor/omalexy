#pragma once

#include <QObject>
#include <QString>

struct wl_display;
struct wl_registry;
struct wl_proxy;

// Injects Wayland pointer movement/clicks/scroll via zwlr_virtual_pointer_manager_v1
// on Hyprland and keyboard input via wtype without requiring root or uinput.
class WaylandInput : public QObject {
    Q_OBJECT

public:
    explicit WaylandInput(QObject *parent = nullptr);
    ~WaylandInput() override;

    bool isPointerReady() const { return m_pointer != nullptr; }
    bool ensureConnected();

    void movePointer(double dx, double dy);
    void movePointerAbsolute(double normX, double normY, int xExtent = 10000, int yExtent = 10000);
    void clickButton(const QString &buttonName, bool down, bool up);
    void scroll(double dx, double dy);
    void sendText(const QString &text);
    void sendKey(const QString &keyName, const QStringList &modifiers = {});

private:
    static void registryGlobal(void *data, struct wl_registry *registry,
                               uint32_t name, const char *interface, uint32_t version);
    static void registryGlobalRemove(void *data, struct wl_registry *registry, uint32_t name);
    uint32_t timestampMs() const;

    struct wl_display *m_display = nullptr;
    struct wl_registry *m_registry = nullptr;
    struct wl_proxy *m_seat = nullptr;
    struct wl_proxy *m_manager = nullptr;
    struct wl_proxy *m_pointer = nullptr;
};

#pragma once

#include <QObject>
#include <QString>

// Optional ALSA sequencer virtual MIDI output port so a connected phone can
// trigger notes, CCs, and program changes in PipeWire/JACK/ALSA DAWs.
class MidiBridge : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool available READ isAvailable NOTIFY statusChanged)
    Q_PROPERTY(QString portName READ portName NOTIFY statusChanged)

public:
    explicit MidiBridge(QObject *parent = nullptr);
    ~MidiBridge() override;

    bool isAvailable() const { return m_available; }
    QString portName() const { return m_portName; }

    void sendNoteOn(int channel, int note, int velocity);
    void sendNoteOff(int channel, int note);
    void sendControlChange(int channel, int controller, int value);
    void sendProgramChange(int channel, int program);

signals:
    void statusChanged();

private:
    bool ensureOpen();

    void *m_seq = nullptr;
    int m_port = -1;
    bool m_available = false;
    QString m_portName;
};

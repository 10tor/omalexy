#include "midi_bridge.h"

#ifdef OMARLEXY_HAS_ALSA
#include <alsa/asoundlib.h>
#endif

MidiBridge::MidiBridge(QObject *parent) : QObject(parent) {
    ensureOpen();
}

MidiBridge::~MidiBridge() {
#ifdef OMARLEXY_HAS_ALSA
    if (m_seq) {
        auto *seq = static_cast<snd_seq_t *>(m_seq);
        if (m_port >= 0)
            snd_seq_delete_simple_port(seq, m_port);
        snd_seq_close(seq);
        m_seq = nullptr;
        m_port = -1;
    }
#endif
}

bool MidiBridge::ensureOpen() {
#ifdef OMARLEXY_HAS_ALSA
    if (m_seq && m_port >= 0)
        return true;

    snd_seq_t *seq = nullptr;
    if (snd_seq_open(&seq, "default", SND_SEQ_OPEN_OUTPUT, SND_SEQ_NONBLOCK) < 0 || !seq)
        return false;

    snd_seq_set_client_name(seq, "Omarlexy MIDI");
    const int port = snd_seq_create_simple_port(
        seq,
        "Omarlexy Out",
        SND_SEQ_PORT_CAP_READ | SND_SEQ_PORT_CAP_SUBS_READ,
        SND_SEQ_PORT_TYPE_MIDI_GENERIC | SND_SEQ_PORT_TYPE_APPLICATION);
    if (port < 0) {
        snd_seq_close(seq);
        return false;
    }

    m_seq = seq;
    m_port = port;
    m_available = true;
    m_portName = QStringLiteral("Omarlexy MIDI:Omarlexy Out");
    emit statusChanged();
    return true;
#else
    return false;
#endif
}

void MidiBridge::sendNoteOn(int channel, int note, int velocity) {
#ifdef OMARLEXY_HAS_ALSA
    if (!ensureOpen())
        return;
    snd_seq_event_t ev;
    snd_seq_ev_clear(&ev);
    snd_seq_ev_set_source(&ev, m_port);
    snd_seq_ev_set_subs(&ev);
    snd_seq_ev_set_direct(&ev);
    snd_seq_ev_set_noteon(&ev, qBound(0, channel, 15), qBound(0, note, 127), qBound(0, velocity, 127));
    snd_seq_event_output_direct(static_cast<snd_seq_t *>(m_seq), &ev);
#else
    Q_UNUSED(channel)
    Q_UNUSED(note)
    Q_UNUSED(velocity)
#endif
}

void MidiBridge::sendNoteOff(int channel, int note) {
#ifdef OMARLEXY_HAS_ALSA
    if (!ensureOpen())
        return;
    snd_seq_event_t ev;
    snd_seq_ev_clear(&ev);
    snd_seq_ev_set_source(&ev, m_port);
    snd_seq_ev_set_subs(&ev);
    snd_seq_ev_set_direct(&ev);
    snd_seq_ev_set_noteoff(&ev, qBound(0, channel, 15), qBound(0, note, 127), 0);
    snd_seq_event_output_direct(static_cast<snd_seq_t *>(m_seq), &ev);
#else
    Q_UNUSED(channel)
    Q_UNUSED(note)
#endif
}

void MidiBridge::sendControlChange(int channel, int controller, int value) {
#ifdef OMARLEXY_HAS_ALSA
    if (!ensureOpen())
        return;
    snd_seq_event_t ev;
    snd_seq_ev_clear(&ev);
    snd_seq_ev_set_source(&ev, m_port);
    snd_seq_ev_set_subs(&ev);
    snd_seq_ev_set_direct(&ev);
    snd_seq_ev_set_controller(&ev, qBound(0, channel, 15), qBound(0, controller, 127), qBound(0, value, 127));
    snd_seq_event_output_direct(static_cast<snd_seq_t *>(m_seq), &ev);
#else
    Q_UNUSED(channel)
    Q_UNUSED(controller)
    Q_UNUSED(value)
#endif
}

void MidiBridge::sendProgramChange(int channel, int program) {
#ifdef OMARLEXY_HAS_ALSA
    if (!ensureOpen())
        return;
    snd_seq_event_t ev;
    snd_seq_ev_clear(&ev);
    snd_seq_ev_set_source(&ev, m_port);
    snd_seq_ev_set_subs(&ev);
    snd_seq_ev_set_direct(&ev);
    snd_seq_ev_set_pgmchange(&ev, qBound(0, channel, 15), qBound(0, program, 127));
    snd_seq_event_output_direct(static_cast<snd_seq_t *>(m_seq), &ev);
#else
    Q_UNUSED(channel)
    Q_UNUSED(program)
#endif
}

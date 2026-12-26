#!/usr/bin/env python3
"""Persistent low-latency TTS worker for Omalexy (Piper in RAM + Edge Neural TTS)."""

import asyncio
import json
import os
import sys
import wave

BASE = os.path.expanduser("~/.local/share/omalexy")
PIPER_MODEL = os.path.join(BASE, "piper", "en_US-amy-medium.onnx")

_piper_voice = None
_edge_tts = None
_loop = None


def get_piper():
    global _piper_voice
    if _piper_voice is None and os.path.exists(PIPER_MODEL):
        from piper.voice import PiperVoice
        _piper_voice = PiperVoice.load(PIPER_MODEL)
    return _piper_voice


def synth_piper(text: str, out_wav: str) -> bool:
    voice = get_piper()
    if voice is None:
        return False
    with wave.open(out_wav, "wb") as wf:
        voice.synthesize_wav(text, wf)
    return os.path.exists(out_wav) and os.path.getsize(out_wav) > 44


async def synth_edge_async(text: str, out_wav: str) -> bool:
    global _edge_tts
    if _edge_tts is None:
        import edge_tts as et
        _edge_tts = et
    comm = _edge_tts.Communicate(text, "en-US-AvaMultilingualNeural", rate="+6%")
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg", "-y", "-loglevel", "error",
        "-i", "pipe:0",
        "-ar", "24000", "-ac", "1",
        "-af", "highpass=f=200,acompressor=threshold=-16dB:ratio=3,volume=2.0",
        out_wav,
        stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.DEVNULL,
        stderr=asyncio.subprocess.DEVNULL,
    )
    total_bytes = 0
    try:
        async for chunk in comm.stream():
            if chunk.get("type") == "audio":
                data = chunk.get("data") or b""
                if data:
                    proc.stdin.write(data)
                    await proc.stdin.drain()
                    total_bytes += len(data)
        proc.stdin.close()
        await proc.stdin.wait_closed()
        rc = await asyncio.wait_for(proc.wait(), timeout=15)
        return rc == 0 and total_bytes >= 256 and os.path.exists(out_wav) and os.path.getsize(out_wav) > 44
    except Exception:
        try:
            proc.kill()
            await asyncio.wait_for(proc.wait(), timeout=5)
        except Exception:
            pass
        return False


def handle_request(req: dict) -> dict:
    global _loop
    req_id = req.get("id", "")
    text = (req.get("text") or "").strip()
    voice = req.get("voice", "ava")
    out_wav = req.get("out", "")
    if not text or not out_wav:
        return {"id": req_id, "ok": False, "error": "empty text or output path"}

    if voice == "ava":
        try:
            if _loop is None:
                _loop = asyncio.new_event_loop()
            if _loop.run_until_complete(synth_edge_async(text, out_wav)):
                return {"id": req_id, "ok": True, "engine": "ava"}
        except Exception:
            pass

    try:
        if synth_piper(text, out_wav):
            return {"id": req_id, "ok": True, "engine": "amy"}
    except Exception as exc:
        return {"id": req_id, "ok": False, "error": str(exc)}

    return {"id": req_id, "ok": False, "error": "no tts backend available"}


def main():
    # Preload Piper model and Edge module once so every subsequent request is instant.
    try:
        get_piper()
    except Exception:
        pass
    try:
        global _edge_tts
        import edge_tts as et
        _edge_tts = et
    except Exception:
        pass

    print(json.dumps({"ready": True}), flush=True)
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
            resp = handle_request(req)
        except Exception as exc:
            resp = {"id": "", "ok": False, "error": str(exc)}
        print(json.dumps(resp), flush=True)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Smoke test against a dedicated, unlocked Android emulator with a generated H.264 frame."""

import argparse
import json
import os
import re
import select
import subprocess
import struct
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.mactablet.display.audio"
ACTIVITY = "com.mactablet.display.MainActivity"
ROOT = Path(__file__).resolve().parents[1]


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="dedicated AVD, e.g. emulator-5554")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--bridge", required=True, help="path to the executable built from bridge/")
    parser.add_argument("--apk", default=ROOT / "android/app/build/outputs/apk/debug/app-debug.apk")
    parser.add_argument("--port", type=int, default=47774)
    return parser.parse_args()


def verify(options):
    if not re.fullmatch(r"emulator-\d+", options.serial):
        raise ValueError("Use a dedicated Android emulator serial, not a physical device.")
    adb = [options.adb, "-s", options.serial]

    def command(*parts, timeout=35):
        return subprocess.check_output([*adb, *map(str, parts)], timeout=timeout).decode().strip()

    def shell(*parts):
        return command("shell", *parts)

    def nodes():
        raw = command("exec-out", "uiautomator", "dump", "/dev/stdout")
        start, end = raw.find("<?xml"), raw.find("</hierarchy>")
        if start == -1 or end == -1:
            return []
        return list(ET.fromstring(raw[start:end + len("</hierarchy>")]).iter("node"))

    def wait_for(text, limit=35):
        deadline = time.monotonic() + limit
        while time.monotonic() < deadline:
            for node in nodes():
                if node.get("text", "").startswith(text):
                    return node
            time.sleep(0.3)
        raise AssertionError(f"Android did not display {text!r}")

    def rendered_screen(limit=45):
        deadline = time.monotonic() + limit
        while time.monotonic() < deadline:
            screen = nodes()
            immersive_hint = next((node for node in screen if node.get("package") == "com.android.systemui"
                                   and node.get("text") in ("Got it", "Entendido")), None)
            if immersive_hint is not None:
                tap(immersive_hint)
                continue
            viewer = any(node.get("content-desc") == "Pantalla remota del Mac" for node in screen)
            waiting = any(node.get("text", "").startswith("Esperando la primera") for node in screen)
            if viewer and not waiting:
                return screen
            time.sleep(0.4)
        raise AssertionError("No decoded frame reached the viewer")

    def tap(node):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
        shell("input", "tap", (x1 + x2) // 2, (y1 + y2) // 2)

    def hide_keyboard():
        if "mInputShown=true" in shell("dumpsys", "input_method"):
            shell("input", "keyevent", "KEYCODE_BACK")

    def enter(field, text):
        tap(field)
        shell("input", "text", text)

    command("install", "-r", options.apk, timeout=90)
    shell("pm", "clear", PACKAGE)
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    keyframe = b"\x01" + subprocess.check_output([
        options.ffmpeg, "-hide_banner", "-loglevel", "error", "-f", "lavfi",
        "-i", "testsrc2=size=640x400:rate=30", "-frames:v", "1", "-c:v", "libx264",
        "-pix_fmt", "yuv420p", "-f", "h264", "pipe:1"
    ], timeout=15)
    server = subprocess.Popen(
        [options.bridge, "-bind", f"127.0.0.1:{options.port}", "-width", "640", "-height", "400"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE,
    )
    assert server.stdin is not None and server.stdout is not None
    messages = bytearray()

    def event(predicate, limit=25):
        deadline = time.monotonic() + limit
        while time.monotonic() < deadline:
            while b"\n" in messages:
                line, remaining = messages.split(b"\n", 1)
                messages[:] = remaining
                data = json.loads(line)
                if predicate(data):
                    return data
            if select.select([server.stdout], [], [], max(0, deadline - time.monotonic()))[0]:
                chunk = os.read(server.stdout.fileno(), 65536)
                if not chunk:
                    raise RuntimeError("Test server exited")
                messages.extend(chunk)
        raise AssertionError("Timed out waiting for the expected server event")

    def send_video():
        event(lambda data: data["type"] == "keyframe")
        server.stdin.write(struct.pack("!I", len(keyframe)) + keyframe)
        server.stdin.flush()

    def test_audio():
        event(lambda data: data["type"] == "audio_start")
        pcm = bytes(480 * 4)
        packet = struct.pack("!BI", 2, 48000) + pcm
        for _ in range(5):
            server.stdin.write(struct.pack("!I", len(packet)) + packet)
            server.stdin.flush()
            time.sleep(0.01)
        pid = shell("pidof", PACKAGE).split()[0]
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            audio = shell("dumpsys", "audio")
            if any(f"/{pid}" in line and "AudioTrack" in line and "started" in line.lower()
                   for line in audio.splitlines()):
                return
            time.sleep(0.25)
        raise AssertionError("Android did not start playback for the received PCM")

    try:
        ready = event(lambda data: data["type"] == "ready")
        command("reverse", "--no-rebind", f"tcp:{options.port}", f"tcp:{options.port}")
        shell("am", "start", "-W", f"{PACKAGE}/{ACTIVITY}")
        fields = [node for node in nodes() if node.get("class") == "android.widget.EditText"]
        if len(fields) != 3:
            raise AssertionError(f"Expected 3 connection fields, found {len(fields)}")
        if options.port != 47774:
            tap(fields[1])
            for _ in range(5):
                shell("input", "keyevent", "KEYCODE_DEL")
            shell("input", "text", str(options.port))
            hide_keyboard()
            fields = [node for node in nodes() if node.get("class") == "android.widget.EditText"]
        enter(fields[2], ready["code"])
        hide_keyboard()
        tap(wait_for("Conectar por USB"))
        send_video()
        screen = rendered_screen()
        test_audio()
        assert all(node.get("text") != "Desconectar" for node in screen)
        surface = next(node for node in screen if node.get("content-desc") == "Pantalla remota del Mac")
        tap(surface)
        event(lambda data: data["type"] == "pointer" and data["action"] == "down")
        event(lambda data: data["type"] == "pointer" and data["action"] == "up")
        shell("input", "keyevent", "KEYCODE_A")
        event(lambda data: data["type"] == "key" and data["action"] == "down" and data.get("key") == 0)
        event(lambda data: data["type"] == "key" and data["action"] == "up" and data.get("key") == 0)
        shell("input", "keyevent", "KEYCODE_BACK")
        wait_for("Conectar por USB")
        event(lambda data: data["type"] == "reset")

        if options.port == 47774:
            fields = [node for node in nodes() if node.get("class") == "android.widget.EditText"]
            enter(fields[0], "10.0.2.2")
            hide_keyboard()
            command("reverse", "--remove", f"tcp:{options.port}")
            tap(wait_for("Conectar por red"))
            send_video()
            rendered_screen()
            test_audio()
            shell("input", "keyevent", "KEYCODE_BACK")
            wait_for("Conectar por red")
            event(lambda data: data["type"] == "reset")
        print("Android OK: TLS, decoded image, PCM playback, touch, keyboard, USB tunnel and disconnect.")
        if options.port == 47774:
            print("Android OK: direct IP connection without the USB tunnel.")
    finally:
        subprocess.run([*adb, "reverse", "--remove", f"tcp:{options.port}"], capture_output=True, timeout=10)
        server.terminate()
        server.wait(timeout=5)


if __name__ == "__main__":
    verify(arguments())

#!/usr/bin/env python3
"""Mide FPS y latencia de MediaCodec a SurfaceFlinger con una animación en el Mac."""

import argparse
import json
import re
import shlex
import statistics
import subprocess
import tempfile
import time
from pathlib import Path

PATTERN = Path(__file__).resolve().parent / "benchmarks/video-pattern.swift"
PACKAGE = "com.mactablet.display.audio"
MAX_TIMESTAMP = (1 << 63) - 1


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--display", default="Mac Tablet Display Audio")
    parser.add_argument("--seconds", type=int, default=10)
    parser.add_argument("--pattern", choices=("light", "full-screen"), default="light")
    parser.add_argument("--json", type=Path, help="guarda resultados y timestamps de SurfaceFlinger")
    options = parser.parse_args()
    if options.seconds < 3:
        parser.error("--seconds debe ser al menos 3")
    return options


class SurfaceStats:
    def __init__(self, executable, serial):
        self.command = [executable, "-s", serial, "shell", "dumpsys", "SurfaceFlinger"]
        layers = []
        for line in self.query("--list").splitlines():
            if f"SurfaceView[{PACKAGE}/" in line and "(BLAST)" in line:
                # Android 16 may wrap the layer name in RequestedLayerState.
                layers.append(line.removeprefix("RequestedLayerState{").split(" parentId=", 1)[0])
        if len(layers) != 1:
            raise RuntimeError("Conecta el visor Audio y comprueba que solo haya una sesión visible.")
        self.layer = shlex.quote(layers[0])

    def query(self, *args):
        return subprocess.check_output([*self.command, *args], text=True, timeout=5)

    def sample(self):
        header, *rows = self.query("--latency", self.layer).splitlines()
        refresh_period = int(header)
        frames = {}
        for row in rows:
            if re.fullmatch(r"\d+\s+\d+\s+\d+", row.strip()):
                desired, present, _ = map(int, row.split())
                if 0 < desired <= present < MAX_TIMESTAMP:
                    frames[present] = desired
        return refresh_period, frames


def distribution(values):
    ordered = sorted(values)
    return {
        "min": round(ordered[0], 3),
        "p50": round(statistics.median(ordered), 3),
        "p95": round(ordered[int(0.95 * (len(ordered) - 1))], 3),
        "p99": round(ordered[int(0.99 * (len(ordered) - 1))], 3),
        "max": round(ordered[-1], 3),
    }


def measure(stats, seconds):
    time.sleep(2)
    _, warmup_frames = stats.sample()
    if not warmup_frames:
        raise RuntimeError("SurfaceFlinger no expone timestamps para esta capa.")
    mark = max(warmup_frames)
    deadline = time.monotonic() + seconds
    frames = {}
    while time.monotonic() < deadline:
        period, sample = stats.sample()
        frames.update((present, desired) for present, desired in sample.items() if present > mark)
        time.sleep(0.2)
    timestamps = sorted(frames)
    if len(timestamps) < 2:
        raise RuntimeError("SurfaceFlinger no registró cuadros nuevos.")
    observed = (timestamps[-1] - timestamps[0]) / 1e9
    if not 0.9 * seconds <= observed <= 1.15 * seconds:
        raise RuntimeError(f"La capa se interrumpió durante la medición ({observed:.2f} s).")
    return {
        "frames": len(timestamps),
        "seconds": round(observed, 3),
        "fps": round((len(timestamps) - 1) / observed, 2),
        "panel_refresh_period_ms": round(period / 1e6, 3),
        "decoder_input_to_android_present_ms": distribution([(t - frames[t]) / 1e6 for t in timestamps]),
        "android_present_interval_ms": distribution([(b - a) / 1e6 for a, b in zip(timestamps, timestamps[1:])]),
        "timestamps": [{"android_codec_input_ns": frames[t], "android_present_ns": t} for t in timestamps],
    }


def main():
    options = arguments()
    stats = SurfaceStats(options.adb, options.serial)
    with tempfile.TemporaryDirectory(prefix="mactablet-bench-") as directory:
        executable = Path(directory) / "video-pattern"
        subprocess.run(["xcrun", "swiftc", str(PATTERN), "-o", str(executable)], check=True)
        pattern = subprocess.Popen([
            str(executable), options.display, str(options.seconds + 4), options.pattern,
        ])
        try:
            results = measure(stats, options.seconds)
            if pattern.wait(timeout=5) != 0:
                raise RuntimeError("El patrón de prueba no se ejecutó en la pantalla seleccionada.")
        finally:
            if pattern.poll() is None:
                pattern.terminate()
                pattern.wait(timeout=5)
    if options.json:
        options.json.write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
    summary = {key: value for key, value in results.items() if key != "timestamps"}
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()

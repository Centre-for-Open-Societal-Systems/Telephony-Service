#!/usr/bin/env python3
"""Run FreeSWITCH and its spool uploader; refuse startup with missing IVR prompts."""
import os
from pathlib import Path
import signal
import subprocess
import sys
import time

from recording_spool import RecordingSpool
from validate_assets import inspect


def main() -> int:
    root = Path(os.getenv("TELEPHONY_IVR_ROOT", "/opt/telephony/ivr"))
    assets = inspect(root)
    if not assets["ready"]:
        print("IVR is not ready: provide approved 8000 Hz mono PCM WAV prompts listed in assets.json.", file=sys.stderr)
        for item in assets["missing"]:
            print("MISSING " + item["path"], file=sys.stderr)
        for item in assets["invalid"]:
            print("INVALID " + item["path"] + ": " + item["reason"], file=sys.stderr)
        return 1
    spool = Path(os.getenv("RECORDING_SPOOL_DIR", "/var/lib/telephony/recordings"))
    try:
        for name in ("EXTERNAL_IP", "FREESWITCH_ESL_PASSWORD"):
            if not os.getenv(name, "").strip():
                raise ValueError(f"{name} is required")
        RecordingSpool.from_environment().check_configuration()
    except ValueError as error:
        print(f"IVR configuration error: {error}", file=sys.stderr)
        return 1
    spool.mkdir(parents=True, exist_ok=True, mode=0o750)
    command = sys.argv[1:] or ["freeswitch", "-nonat", "-nc", "-nf"]
    uploader_command = [sys.executable, str(Path(__file__).with_name("recording_spool.py"))]
    switch = subprocess.Popen(command)
    uploader = subprocess.Popen(uploader_command)
    stopping = False

    def stop(*_):
        nonlocal stopping
        stopping = True
        if switch.poll() is None:
            switch.terminate()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    try:
        while switch.poll() is None:
            if uploader.poll() is not None and not stopping:
                print("Recording uploader stopped; restarting with its durable spool.", file=sys.stderr)
                time.sleep(1)
                uploader = subprocess.Popen(uploader_command)
            time.sleep(0.2)
        return switch.returncode
    finally:
        if uploader.poll() is None:
            uploader.terminate()
        try:
            uploader.wait(timeout=10)
        except subprocess.TimeoutExpired:
            uploader.kill()
            uploader.wait()


if __name__ == "__main__":
    raise SystemExit(main())

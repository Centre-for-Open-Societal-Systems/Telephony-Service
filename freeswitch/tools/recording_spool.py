#!/usr/bin/env python3
"""Deliver closed recordings to internal lead-service without loading audio in RAM.

A recording becomes eligible only when FreeSWITCH atomically writes <UUID>.ready.json
from its post-close hook. The corresponding WAV remains local until central acceptance
has propagated back through lead-service with a matching submission receipt.
"""
from __future__ import annotations

import argparse
import fcntl
import json
import logging
import os
from pathlib import Path
import signal
import struct
import subprocess
import tempfile
import threading
import time
from urllib.parse import urlsplit
import uuid
import wave

LOG = logging.getLogger("recording-spool")


class RecordingSpool:
    def __init__(self, directory: Path, relay_url: str, token: str, *, timeout: int = 360):
        self.directory = directory
        self.relay_url = relay_url.rstrip("/")
        self.token = token
        self.timeout = timeout

    @classmethod
    def from_environment(cls) -> RecordingSpool:
        return cls(Path(os.getenv("RECORDING_SPOOL_DIR", "/var/lib/telephony/recordings")),
                   os.getenv("RECORDING_RELAY_URL", "http://lead-service:8080"),
                   os.getenv("RECORDING_UPLOAD_TOKEN", ""),
                   timeout=int(os.getenv("RECORDING_UPLOAD_TIMEOUT_SECONDS", "360")))

    @staticmethod
    def recording_id(path: Path) -> str:
        value = path.name.split(".", 1)[0]
        if str(uuid.UUID(value)) != value:
            raise ValueError("manifest filename must contain a canonical UUID")
        return value

    def check_configuration(self) -> None:
        endpoint = urlsplit(self.relay_url)
        if endpoint.scheme not in {"http", "https"} or not endpoint.hostname or endpoint.username or endpoint.password or endpoint.query or endpoint.fragment:
            raise ValueError("RECORDING_RELAY_URL must be an HTTP(S) base URL without credentials, query, or fragment")
        if not self.token.strip() or any(ord(c) < 32 or ord(c) == 127 for c in self.token):
            raise ValueError("RECORDING_UPLOAD_TOKEN is required and must not contain control characters")
        if self.timeout <= 0:
            raise ValueError("upload HTTP timeout must be positive")

    def audio_metadata(self, audio: Path) -> dict:
        if audio.is_symlink() or not audio.is_file():
            raise ValueError("recording must be a local regular WAV file")
        size = audio.stat().st_size
        with audio.open("rb") as stream:
            header = stream.read(12)
        if len(header) != 12 or header[:4] != b"RIFF" or header[8:] != b"WAVE":
            raise ValueError("recording is not a RIFF/WAVE file")
        if struct.unpack("<I", header[4:8])[0] + 8 != size:
            raise ValueError("WAV header is not finalized or file is truncated")
        with wave.open(str(audio), "rb") as stream:
            if (stream.getnchannels(), stream.getsampwidth(), stream.getframerate(), stream.getcomptype()) != (1, 2, 8000, "NONE"):
                raise ValueError("recording must be mono 16-bit PCM at 8000 Hz")
            frames = stream.getnframes()
            if frames <= 0:
                raise ValueError("recording contains no captured audio frames")
            duration = frames / stream.getframerate()
        return {"contentType": "audio/wav", "durationSeconds": duration, "sizeBytes": size}

    def prepare(self, ready: Path) -> tuple[str, Path, dict]:
        recording_id = self.recording_id(ready)
        if ready.is_symlink():
            raise ValueError("manifest must not be a symlink")
        metadata = json.loads(ready.read_text(encoding="utf-8"))
        if not isinstance(metadata, dict) or metadata.get("schemaVersion") != 2:
            raise ValueError("recording metadata must have schemaVersion 2")
        if metadata.get("recordingId") != recording_id or metadata.get("uniqueId") != recording_id:
            raise ValueError("recordingId, uniqueId, and manifest filename must match")
        if not metadata.get("serviceId") or not metadata.get("submissionType"):
            raise ValueError("recording must identify a service and submission type")
        if metadata.get("voiceStatus") not in {"SPEECH_DETECTED", "NO_SPEECH"}:
            raise ValueError("recording needs an explicit voiceStatus")
        if metadata.get("finishReason") not in {"DTMF", "HANGUP", "SILENCE_TIMEOUT"}:
            raise ValueError("recording needs an explicit finishReason")
        if metadata.get("captureStatus") != "COMPLETE":
            raise ValueError("recording is not marked closed and complete")
        audio = self.directory / f"{recording_id}.wav"
        metadata["recording"] = self.audio_metadata(audio)
        return recording_id, audio, metadata

    @staticmethod
    def form_file(path: Path, content_type: str) -> str:
        escaped = str(path).replace("\\", "\\\\").replace('"', '\\"')
        return f'@"{escaped}";type={content_type}'

    def post(self, recording_id: str, audio: Path, metadata: dict) -> tuple[int, dict | None]:
        # curl reads the file directly. A header on stdin keeps the token out of
        # process listings and avoids placing it in logs or persistent temp files.
        descriptor, filename = tempfile.mkstemp(prefix=f".{recording_id}-", suffix=".upload.json", dir=self.directory)
        response_descriptor, response_filename = tempfile.mkstemp(prefix=f".{recording_id}-", suffix=".response.json", dir=self.directory)
        os.close(response_descriptor)
        try:
            with os.fdopen(descriptor, "w", encoding="utf-8") as stream:
                json.dump(metadata, stream, ensure_ascii=False, separators=(",", ":"))
            command = [
                "curl", "--silent", "--show-error", "--request", "PUT",
                "--connect-timeout", "5", "--max-time", str(self.timeout),
                "--output", response_filename, "--write-out", "%{http_code}",
                "--header", "@-",
                "--form", "metadata=" + self.form_file(Path(filename), "application/json"),
                "--form", "recording=" + self.form_file(audio, "audio/wav"),
                f"{self.relay_url}/api/v1/recordings/{recording_id}",
            ]
            result = subprocess.run(command, input=f"Authorization: Bearer {self.token}\n", text=True,
                                    capture_output=True, timeout=self.timeout + 10, check=False)
            if result.returncode:
                raise RuntimeError(f"recording relay transfer failed (curl exit {result.returncode})")
            status = int(result.stdout.strip())
            response = None
            if Path(response_filename).stat().st_size <= 65536:
                try:
                    response = json.loads(Path(response_filename).read_text(encoding="utf-8"))
                except (ValueError, UnicodeError):
                    pass
            return status, response
        finally:
            Path(filename).unlink(missing_ok=True)
            Path(response_filename).unlink(missing_ok=True)

    def acknowledge(self, recording_id: str) -> None:
        destination = self.directory / f"{recording_id}.accepted.json"
        temporary = destination.with_suffix(".tmp")
        with temporary.open("w", encoding="utf-8") as stream:
            json.dump({"recordingId": recording_id, "acceptedAt": time.time()}, stream)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, destination)
        descriptor = os.open(self.directory, os.O_RDONLY)
        try:
            os.fsync(descriptor)
        finally:
            os.close(descriptor)

    def cleanup_accepted(self, acknowledgement: Path) -> None:
        recording_id = self.recording_id(acknowledgement)
        payload = json.loads(acknowledgement.read_text(encoding="utf-8"))
        if payload.get("recordingId") != recording_id:
            raise ValueError("invalid local acknowledgement")
        for suffix in (".wav", ".active.json", ".ready.json"):
            (self.directory / (recording_id + suffix)).unlink(missing_ok=True)
        acknowledgement.unlink(missing_ok=True)

    def scan_once(self) -> bool:
        self.directory.mkdir(parents=True, exist_ok=True)
        success = True
        with (self.directory / ".uploader.lock").open("a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                return True
            for accepted in sorted(self.directory.glob("*.accepted.json")):
                try:
                    self.cleanup_accepted(accepted)
                except (OSError, ValueError, json.JSONDecodeError) as error:
                    LOG.error("Could not clean accepted recording %s: %s", accepted.name, error)
                    success = False
            try:
                self.check_configuration()
            except ValueError as error:
                LOG.error("Upload disabled; spool retained: %s", error)
                return False
            for ready in sorted(self.directory.glob("*.ready.json")):
                try:
                    recording_id, audio, metadata = self.prepare(ready)
                    status, receipt = self.post(recording_id, audio, metadata)
                    accepted = (200 <= status < 300 and isinstance(receipt, dict)
                                and receipt.get("recordingId") == recording_id
                                and receipt.get("status") in ("submitted", "already_submitted"))
                    if not accepted:
                        LOG.warning("Recording %s retained after relay HTTP %s", recording_id, status)
                        success = False
                        continue
                    self.acknowledge(recording_id)
                    self.cleanup_accepted(self.directory / f"{recording_id}.accepted.json")
                    LOG.info("Recording %s accepted centrally; local spool removed", recording_id)
                except (EOFError, OSError, ValueError, wave.Error, RuntimeError, subprocess.SubprocessError) as error:
                    LOG.error("Recording %s retained: %s", ready.name, error)
                    success = False
        return success


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true", help="scan and retry the spool once")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    spool = RecordingSpool.from_environment()
    if args.once:
        return 0 if spool.scan_once() else 1
    interval = float(os.getenv("RECORDING_SPOOL_RETRY_SECONDS", "30"))
    if interval <= 0:
        parser.error("RECORDING_SPOOL_RETRY_SECONDS must be positive")
    stopping = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stopping.set())
    signal.signal(signal.SIGINT, lambda *_: stopping.set())
    while not stopping.is_set():
        try:
            spool.scan_once()  # Includes the initial startup scan.
        except Exception:
            LOG.exception("Spool scan failed; files retained for the next retry")
        stopping.wait(interval)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

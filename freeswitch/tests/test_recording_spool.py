import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import uuid
import wave

from freeswitch.tools.recording_spool import RecordingSpool
from freeswitch.tools.validate_assets import inspect


def write_silent_audio(path):
    with wave.open(str(path), "wb") as audio:
        audio.setparams((1, 2, 8000, 0, "NONE", "not compressed"))
        audio.writeframes(b"\0" * 16000)


class RecordingSpoolTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.recording_id = str(uuid.uuid4())
        self.audio = self.root / f"{self.recording_id}.wav"
        self.ready = self.root / f"{self.recording_id}.ready.json"
        self.active = self.root / f"{self.recording_id}.active.json"
        self.spool = RecordingSpool(self.root, "http://localhost:8080", "test-token")
        write_silent_audio(self.audio)
        self.payload = {
            "schemaVersion": 2,
            "uniqueId": self.recording_id,
            "recordingId": self.recording_id,
            "serviceId": "access-to-grievance",
            "submissionType": "RECORDED_GRIEVANCE",
            "voiceStatus": "NO_SPEECH",
            "finishReason": "HANGUP",
            "captureStatus": "COMPLETE",
        }
        self.ready.write_text(json.dumps(self.payload))
        self.active.write_text(json.dumps(self.payload))

    def test_only_matching_acceptance_removes_recording(self):
        for status, response in [
            (502, None),
            (200, None),
            (200, {"status": "audit_only", "recordingId": self.recording_id}),
            (200, {"status": "submitted", "recordingId": str(uuid.uuid4())}),
        ]:
            with self.subTest(status=status, response=response):
                with patch.object(self.spool, "post", return_value=(status, response)):
                    self.assertFalse(self.spool.scan_once())
                self.assertTrue(self.audio.exists())
                self.assertTrue(self.ready.exists())
        with patch.object(self.spool, "post", return_value=(
            200, {"status": "already_submitted", "recordingId": self.recording_id}
        )) as send:
            self.assertTrue(self.spool.scan_once())
            metadata = send.call_args.args[2]
            self.assertEqual(metadata["voiceStatus"], "NO_SPEECH")
            self.assertEqual(metadata["recording"], {
                "contentType": "audio/wav", "durationSeconds": 1.0, "sizeBytes": 16044
            })
        self.assertFalse(self.audio.exists())
        self.assertFalse(self.ready.exists())
        self.assertFalse(self.active.exists())

    def test_open_and_truncated_recordings_never_upload(self):
        with patch.object(self.spool, "post") as send:
            self.ready.unlink()
            self.assertTrue(self.spool.scan_once())
            self.ready.write_text(json.dumps(self.payload))
            self.audio.write_bytes(self.audio.read_bytes()[:-2])
            self.assertFalse(self.spool.scan_once())
            send.assert_not_called()
        self.assertTrue(self.audio.exists())

    def test_persisted_receipt_resumes_cleanup_after_restart(self):
        self.spool.acknowledge(self.recording_id)
        restarted = RecordingSpool(self.root, self.spool.relay_url, self.spool.token)
        with patch.object(restarted, "post") as send:
            self.assertTrue(restarted.scan_once())
            send.assert_not_called()
        self.assertFalse(self.audio.exists())


class PromptValidationTest(unittest.TestCase):
    def test_readiness_requires_all_prompts_to_have_supported_audio(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "assets.json").write_text(json.dumps({
                "required": [{"path": "prompt.wav", "text": "Test fixture"}]
            }))
            self.assertEqual(len(inspect(root)["missing"]), 1)
            path = root / "prompt.wav"
            path.write_bytes(b"invalid audio")
            self.assertEqual(len(inspect(root)["invalid"]), 1)
            write_silent_audio(path)
            self.assertTrue(inspect(root)["ready"])

    def test_feature_prompts_are_required_when_enabled(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "assets.json").write_text(json.dumps({
                "required": [{"path": "credit.wav", "text": "Credit prompt",
                              "requiredWhen": "CREDIT_RECORDING_ENABLED"}]
            }))
            with patch.dict("os.environ", {"CREDIT_RECORDING_ENABLED": "false"}):
                self.assertTrue(inspect(root)["ready"])
            with patch.dict("os.environ", {"CREDIT_RECORDING_ENABLED": "true"}):
                self.assertEqual(len(inspect(root)["missing"]), 1)
                self.assertFalse(inspect(root)["ready"])
                (root / "credit.wav").write_bytes(b"invalid audio")
                self.assertEqual(len(inspect(root)["invalid"]), 1)
                write_silent_audio(root / "credit.wav")
                self.assertTrue(inspect(root)["ready"])

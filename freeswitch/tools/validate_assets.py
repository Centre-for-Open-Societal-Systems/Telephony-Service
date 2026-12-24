#!/usr/bin/env python3
"""Validate approved IVR prompts; report missing recordings instead of generating speech."""
import argparse
import json
import os
from pathlib import Path
import wave


def inspect(root: Path) -> dict:
    manifest = json.loads((root / "assets.json").read_text(encoding="utf-8"))
    missing, invalid, seen = [], [], set()
    for asset in manifest["required"]:
        relative = asset["path"]
        path = root / relative
        if relative in seen or not path.resolve().is_relative_to(root.resolve()):
            invalid.append({"path": relative, "reason": "duplicate or unsafe prompt path"})
            continue
        seen.add(relative)
        if not path.is_file():
            required_when = asset.get("requiredWhen")
            if required_when and os.getenv(required_when) != "true":
                continue
            missing.append({"path": relative, "text": asset["text"]})
            continue
        try:
            with wave.open(str(path), "rb") as audio:
                if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate(), audio.getcomptype()) != (1, 2, 8000, "NONE") or audio.getnframes() <= 0:
                    raise ValueError("expected nonempty mono 16-bit PCM WAV at 8000 Hz")
                audio.setpos(audio.getnframes() - 1)
                if len(audio.readframes(1)) != 2:
                    raise ValueError("truncated WAV data")
        except (EOFError, OSError, wave.Error, ValueError) as error:
            invalid.append({"path": relative, "reason": str(error)})
    return {"ready": not missing and not invalid, "missing": missing, "invalid": invalid}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1] / "ivr")
    parser.add_argument("--allow-missing", action="store_true", help="validate present assets while preparing an image; never used at runtime")
    parser.add_argument("--quiet", action="store_true")
    args = parser.parse_args()
    result = inspect(args.root)
    if not args.quiet:
        print(json.dumps(result, indent=2, ensure_ascii=False))
    return 0 if not result["invalid"] and (args.allow_missing or not result["missing"]) else 1


if __name__ == "__main__":
    raise SystemExit(main())

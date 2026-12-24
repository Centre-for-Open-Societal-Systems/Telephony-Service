# Access to Credit

Digit `1` selects `access-to-credit` and sets `CREDIT_REQUEST` before playing
the first prompt. A caller who hangs up during the prompt still creates a
credit request.

Set `CREDIT_RECORDING_ENABLED=true` on FreeSWITCH to invite the caller to
explain why they need credit. The shared recorder plays a beep, records the
caller, and plays a warning after five seconds of initial silence. It gives
the caller another five seconds after the warning. Speech can interrupt the
warning. After speech, five continuous seconds of silence ends the call.
The caller can also finish with `#` or by hanging up. A completed silent WAV
is delivered with `voiceStatus=NO_SPEECH`. A call ending before recording
starts or a failed capture produces a JSON credit request.

The default of `CREDIT_RECORDING_ENABLED=false` plays the original
acknowledgement and submits JSON. Enable recording once the central Leads API
supports [multipart credit intake](../../../../docs/central-lead-api.md).

Each language needs `menu-option.wav` and `acknowledgement.wav`. For recording,
provide `introduction.wav` and `no-speech-warning.wav` in both `audio/en/`
and `audio/am/`. Use the scripts in [the prompt manifest](../../assets.json)
and the established Bella voice. Export each file as 8 kHz mono, 16-bit PCM WAV.
Validate the full recording prompt set from the repository root:

```sh
CREDIT_RECORDING_ENABLED=true python3 freeswitch/tools/validate_assets.py
```

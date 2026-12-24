# FreeSWITCH IVR

The public dialplan answers through `ivr/main.lua`. The shared language menu
then plays the option prompts for the services in `ivr/registry.lua`. Each
registered service owns its flow and English and Amharic audio.

## Prompts

`ivr/assets.json` lists the required audio paths, spoken scripts, and source of
each recording. The current set uses Eleven v4 with the Bella voice. Export
replacement prompts as mono, 16-bit PCM WAV at 8 kHz.

```sh
python3 freeswitch/tools/validate_assets.py
```

The validator reports missing and invalid files. The image can be built while
prompts are being prepared. Its entrypoint verifies that the prompts required
by the runtime configuration are present and valid before FreeSWITCH starts.

Credit recording is controlled by `CREDIT_RECORDING_ENABLED` (default `false`).
Assets with a `requiredWhen` field in the manifest are required when the named
environment variable is set to `true`. To validate all credit recording prompts,
run `CREDIT_RECORDING_ENABLED=true python3 freeswitch/tools/validate_assets.py`.

## Recording delivery

On recording close, FreeSWITCH publishes a ready manifest alongside the WAV.
The upload worker reads the file directly and sends it as multipart to the
internal lead-service. HTTP errors, interruptions, and unexpected responses
leave the file in the persistent spool. An accepted receipt must match the
recording ID before cleanup. Active, failed and incomplete recordings are
retained for investigation.

Configure the spool volume and required runtime variables using the
[runtime integration notes](../docs/runtime-integration.md). The worker waits
up to 360 seconds per upload attempt by default. Set
`RECORDING_UPLOAD_TIMEOUT_SECONDS` to suit expected file sizes and the central
API timeout.

## Local checks

From the repository root:

```sh
lua freeswitch/tests/call_flow_test.lua
python3 -m unittest discover -s freeswitch/tests -v
python3 freeswitch/tools/validate_assets.py --allow-missing
```

The tests exercise the Lua call flow with session doubles and check how the
Python uploader handles relay receipts and invalid files. Confirm DTMF, recording finalization,
audio levels and timing with staging SIP calls.

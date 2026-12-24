# Central Leads API integration

Configure both full URLs, including their schemes. The endpoints can share the
same origin.

| IVR selection | Central request | Configuration |
|---|---|---|
| Access to Credit | `POST /leads/v1/initiate` with JSON | `LEAD_REGISTRY_URL` |
| Access to Credit (recording) | `POST /leads/v1/initiate` with multipart form data | `LEAD_REGISTRY_URL` |
| Access to Grievance | `POST /grievance/v1/create` with multipart form data | `GRIEVANCE_REGISTRY_URL` |

The JSON route also carries the existing `CALLBACK_REQUEST` for callers who did
not select a service. Confirm that the receiving system handles this as a general
callback. The earlier Leads API's credit webhook does not demonstrate separate
callback handling.

When authentication is required, configure
`LEAD_REGISTRY_API_KEY_HEADER` and `LEAD_REGISTRY_API_KEY_VALUE` for JSON leads
and recorded credit requests,
or `GRIEVANCE_REGISTRY_API_KEY_HEADER` and `GRIEVANCE_REGISTRY_API_KEY_VALUE`
for grievances. The recordings endpoint inside Telephony uses its own bearer
token configured through `RECORDING_UPLOAD_TOKEN`.

## Recorded credit requests

The multipart credit contract below is the proposed extension for the central
Leads API. Local SIP tests verified delivery against a stub. Confirm that the
deployed receiver accepts the multipart request and returns the stored-audio
receipt before setting `CREDIT_RECORDING_ENABLED=true` on FreeSWITCH in a shared
environment.

Telephony sends JSON for requests without a completed recording and multipart
for completed recordings to the same credit endpoint. The call retains the existing
`CREDIT_REQUEST` and `access-to-credit` identities.

| Multipart part | Value |
|---|---|
| `metadata` | The normal credit JSON payload with `Content-Type: application/json`, including `recordingId`, `captureStatus`, `voiceStatus`, `finishReason`, and the `recording` descriptor |
| `file` | The finalized binary WAV with `Content-Type: audio/wav` |

An example stored-audio response for credit is:

```json
{
  "result": {
    "leadId": "credit-lead-123",
    "audio_object_key": "credit-audio/credit-lead-123.wav",
    "audio_url": "https://example.test/credit-audio/credit-lead-123.wav",
    "audio_size": 16044
  }
}
```

Credit recording delivery requires a successful HTTP response with those
receipt fields and a positive audio size. The receiver should deduplicate by
`Idempotency-Key` and return the stored-audio receipt on retries.
A completed silent WAV is sent with `NO_SPEECH`. A failed capture is submitted
using the JSON credit path, with `captureStatus=FAILED` and the capture error
when available. Once a completed recording is awaiting delivery, Telephony
retains the source audio and retries the multipart request. The proposed
audio limit is 10 MB (10,000,000 bytes), matching the grievance intake limit.

## Recorded grievances

FreeSWITCH uploads the original `metadata` JSON and `recording` WAV to the
internal telephony lead-service. Telephony validates the audio, audits the call
and forwards the following parts to the central grievance endpoint.

| Multipart part | Value |
|---|---|
| `phone_number` | National significant number as text, such as `911000111` |
| `country_code` | International prefix as text, such as `+251` |
| `description` | IVR source, voice status and Telephony call ID as text |
| `timestamp` | Call start time as ISO 8601 text |
| `file` | Binary WAV with `Content-Type: audio/wav` |

The Grievance API contract comes from the Leads API Manager Postman collection.
Telephony splits the calling number into country code and national number.
`GRIEVANCE_DEFAULT_REGION` defaults to `ET` for callers without an international
prefix. A silent capture still carries WAV audio and `NO_SPEECH` in the
description. FreeSWITCH records until hangup, keypad finish or the applicable
silence timeout. WAVs over 10 MB (10,000,000 bytes) are retained in the local
spool and the relay returns `413` without forwarding the file.

## Acknowledgement and retries

All central requests send the call UUID in the `Idempotency-Key` header. Retrying
a grievance reuses the same UUID and request contents. Confirm that the deployed
Grievance API honors this key. The Postman collection does not establish its
behavior when a request must be replayed after a timeout.

A grievance acceptance needs a successful HTTP response with
`result.grievanceId`, `result.audio_url`, `result.audio_object_key`, and a
positive `result.audio_size`. The central API owns durable audio storage.
Telephony acknowledges FreeSWITCH after validating that receipt and committing
its local delivery state. A failed request or missing receipt leaves the source
recording in the spool for investigation and retry.

Local HTTP integration tests exercise both contracts and verify the actual paths,
part names and acknowledgement behavior. Use a staging call to confirm that the
deployed grievance route stores the file and returns the expected receipt.

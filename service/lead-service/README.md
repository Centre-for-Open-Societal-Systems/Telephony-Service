# Telephony lead service

One shared intake and delivery service for credit requests with optional recordings, recorded grievances, and callback requests. It audits call events in PostgreSQL and forwards actionable submissions to the central lead endpoint. The central service owns business routing and durable recording storage. This repository has no S3 client or recording-download API.

## Call events

`POST /api/v1/call-events` accepts JSON:

```json
{
  "schemaVersion": 2,
  "eventType": "CALL_HANGUP",
  "uniqueId": "6635131f-c00c-4e20-8a14-a01daf9d9414",
  "callerNumber": "+251911000111",
  "calledNumber": "+251712345678",
  "context": "public",
  "timestamp": "2026-11-30T09:00:00Z",
  "serviceId": "access-to-credit",
  "submissionType": "CREDIT_REQUEST",
  "ivrLanguage": "EN",
  "serviceData": {},
  "rawHeaders": {}
}
```

`CALL_START` and `CALL_ANSWER` are audit events. `CALL_HANGUP` creates or finds one idempotent submission per call. Supported feature mappings:

| Selected service | Submission type | Delivery |
|---|---|---|
| `access-to-credit` | `CREDIT_REQUEST` | JSON, or multipart metadata and WAV for a completed recording |
| `access-to-grievance` | `RECORDED_GRIEVANCE` | Multipart metadata and WAV audio |
| `null` | `CALLBACK_REQUEST` | JSON with `MENU_TIMEOUT`, `EARLY_HANGUP`, or `INVALID_MENU_SELECTION` callback reason |

Once credit is selected, an early hangup remains a credit request. A final event without any selection becomes a callback request. Legacy events without `schemaVersion` (or with version 1) retain the original missed-call credit payload shape. Version 2 uses UUID call identifiers and rejects unknown services and contradictory submission types.

Invalid or withheld callers are audited with `INVALID_CALLER`; they do not create actionable submissions. A feature requiring a recording reports `captureStatus=FAILED` or `NOT_STARTED` as audit-only. Credit treats failed or unstarted capture as a JSON request. A completed credit recording, including silence, waits for multipart delivery. Capture failure details are retained in the audit.

An accepted JSON event returns `200` with `status=accepted` or `audit_only` and an audit event ID. Audit or intake persistence failures return non-2xx so the event publisher retries. An event acknowledgement is not a claim that the central service has accepted a lead.

## Recording upload

FreeSWITCH sends the finalized recording directly to:

```text
PUT /api/v1/recordings/{recordingId}
Authorization: Bearer <RECORDING_UPLOAD_TOKEN>
Content-Type: multipart/form-data
```

Parts:

- `metadata`: `application/json`, containing the version-2 call envelope above, the recording feature's service ID/submission type, and the fields below.
- `recording`: `audio/wav`, containing the finalized mono 8 kHz, 16-bit PCM WAV file.

```json
{
  "recordingId": "6635131f-c00c-4e20-8a14-a01daf9d9414",
  "captureStatus": "COMPLETE",
  "voiceStatus": "NO_SPEECH",
  "finishReason": "SILENCE_TIMEOUT",
  "recording": {
    "contentType": "audio/wav",
    "durationSeconds": 10.0,
    "sizeBytes": 160044
  }
}
```

These recording fields are additional fields of the same metadata object, not a second metadata part. The path recording ID, metadata recording ID, and call UUID must match. `voiceStatus` is `SPEECH_DETECTED` or `NO_SPEECH`; `finishReason` is `DTMF`, `HANGUP`, or `SILENCE_TIMEOUT`. Speech classification is reported by the FreeSWITCH capture logic; the lead service does not infer speech from file size. A no-speech capture with valid audio is still a recorded grievance.

The receiver checks the finalized RIFF/WAVE header, PCM format, file size, duration, and SHA-256 without loading audio into memory. Servlet multipart handling uses request-scoped disk files; this service does not maintain a durable audio directory. FreeSWITCH owns the persistent source spool and must retain it until the acknowledged response below.

Success responses are `200` JSON with `status=submitted` or `already_submitted` and the matching `recordingId`. Success requires the central Leads API's service-specific stored-audio receipt and a committed local receipt. A repeat with changed audio, caller identity, or normalized recording metadata returns `409`.

Failures:

| Status | Meaning / source behaviour |
|---|---|
| `400` | Invalid identifiers, metadata, or WAV; retain/quarantine the source for investigation |
| `401` | Missing/invalid bearer token; retain source |
| `409` | Delivery in progress or conflicting replay; retain source and retry or investigate |
| `413` | Audio exceeds the service's 10 MB intake limit; retain source for review |
| `422` | Invalid caller, excluded context, or failed capture; audited but not submitted; retain/quarantine source |
| `502` | Central delivery or receipt persistence was not durably acknowledged; retain source and retry |
| `503` | Upload token or recording endpoint is not configured; retain source |

The bearer check runs before multipart parsing and fails closed when the token is empty. Recordings may arrive before or after their final call event. Completed recordings await multipart delivery in `WAITING_FOR_RECORDING`. An unfinished optional capture may switch to JSON after a confirmed capture failure, before any recording delivery claim.

## Central endpoint contract

Credit without audio and callbacks use JSON at `LEAD_REGISTRY_URL` (`/leads/v1/initiate`). Completed credit recordings use the same endpoint with a JSON `metadata` part and the WAV in `file`, under the proposed contract in [the central API guide](../../docs/central-lead-api.md). Recorded grievances use `GRIEVANCE_REGISTRY_URL` (`/grievance/v1/create`) with `phone_number`, `country_code`, `description`, `timestamp`, and the binary WAV in `file`. `GRIEVANCE_DEFAULT_REGION` defaults to `ET` for numbers with no country code. Every attempt sends `Idempotency-Key: <call UUID>` (`leadId` in the normalized payload).

The grievance response must include `result.grievanceId`, `audio_object_key`, `audio_url`, and a positive `audio_size`. The proposed credit receipt has the same audio fields with `result.leadId`. A timeout after central acceptance can produce a repeated HTTP request. Telephony row locking and renewable claims prevent ordinary concurrent delivery. Confirm that the central API deduplicates the stable identity across network and acknowledgement failures.

JSON deliveries use the existing bounded retry policy: five failed attempts, exponential delay, then `FAILED_PERMANENT`. The stale sweeper recovers abandoned claims. Recording deliveries are retried by FreeSWITCH with the actual source file; this service does not claim to retry audio from a local file path. Upload claims renew while network transfer is active; HTTP runs outside database transactions.

## Adding a feature

Implement a Spring component under `features/<feature>/` implementing `ServicePayloadMapper`: declare `serviceId()`, `submissionType()`, optional `normalize()` rules, and `contribute()` payload fields. Set its recording policy (`NONE`, `OPTIONAL`, or `REQUIRED`) and use `RecordingFields` for shared recording identity and outcome fields. `serviceData` holds custom fields without overriding the shared caller/service envelope.

New mapper beans are discovered automatically. Add the corresponding FreeSWITCH module/menu registration and ensure the receiving endpoint supports the feature's payload. A recording feature also registers a `RecordingDelivery` component for its service ID. It validates the service's upload limit and business metadata, prepares the outbound request, and verifies the central audio receipt. The shared recording intake handles WAV validation, submission claims, and acknowledgement. Use `RecordingMultipartClient` for streaming the WAV with service-specific multipart fields. The callback mapper owns the null-service route.

## Configuration and database

Required production settings are `DB_URL`, `DB_USER`, `DB_PASSWORD`, `LEAD_CONTEXT`, `LEAD_REGISTRY_URL`, `GRIEVANCE_REGISTRY_URL`, and `RECORDING_UPLOAD_TOKEN`. Optional authentication uses `LEAD_REGISTRY_API_KEY_HEADER` and `LEAD_REGISTRY_API_KEY_VALUE` for JSON leads and recorded credit requests, and `GRIEVANCE_REGISTRY_API_KEY_HEADER` and `GRIEVANCE_REGISTRY_API_KEY_VALUE` for grievances. `RECORDING_UPLOAD_READ_TIMEOUT_SECONDS` sets the central recording response timeout (default 300 seconds).

FreeSWITCH imposes no recording duration limit. The internal endpoint uses disk-backed multipart input and rejects grievance and credit WAVs above 10 MB before forwarding them. Provision sufficient temporary disk and a persistent FreeSWITCH spool. Protect the internal endpoint with network restrictions as well as the upload token.

Flyway owns the schema and Hibernate validates it. `V1__baseline.sql` describes the original missed-call schema without IVR columns. Fresh databases run V1 then V2. Existing Hibernate-created databases baseline at version 1 and run the additive service-submission migration. Take a database backup before a production rollout; test against the actual deployed schema first. The migration tests also verify upgrades from the original `68e32b9` Hibernate entity model and preservation of existing leads.

## Build and tests

JDK 17+ and Maven are required:

```bash
mvn -f service/lead-service/pom.xml verify
```

The PostgreSQL and full HTTP integration tests run only when an isolated database is explicitly supplied. They create and drop uniquely named schemas, never the public schema:

```bash
TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/telephony_test \
TEST_DATABASE_USER=telephony_test TEST_DATABASE_PASSWORD=test \
mvn -f service/lead-service/pom.xml verify
```

Coverage includes feature registration, legacy compatibility, callbacks, no-speech recordings, finalized WAV validation, authenticated HTTP multipart delivery to a central stub, out-of-order and duplicate events/uploads, concurrent upload claims, central failures, and a forced database failure after central acceptance.

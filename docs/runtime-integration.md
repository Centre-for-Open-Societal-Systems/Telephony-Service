# Runtime integration and release checks

This repository packages the application. Apply the runtime interfaces below in
Telephony-Infrastructure; no Compose, Helm or Terraform topology is introduced here.

## FreeSWITCH and call observation

FreeSWITCH accepts SIP/RTP from the carrier through the configured ingress. Its
public signalling/media address remains `EXTERNAL_IP`. SIP port 5060, G.711
PCMU/PCMA and negotiated telephone-event DTMF remain the interoperability baseline.

The event publisher now connects **to** FreeSWITCH on ESL port 8021. The old
dialplan socket handoff to event-publisher port 8084 is removed. Set the following
values for the actual network topology rather than assuming containers share
loopback addresses:

| Component | Configuration |
|---|---|
| FreeSWITCH | `EXTERNAL_IP`, `FREESWITCH_ESL_PASSWORD`, `ESL_LISTEN_IP` |
| Event publisher | `FREESWITCH_ESL_HOST`, `FREESWITCH_ESL_PORT` (8021), matching `FREESWITCH_ESL_PASSWORD` |
| Event publisher | `LEAD_SERVICE_URL` pointing to the internal telephony lead-service |
| Internal lead-service | `LEAD_CONTEXT` including `public`; database settings |

ESL is a control interface. Restrict it to the application network with the
FreeSWITCH ACL and network policies/firewalls; it is not a carrier-facing port.
Carrier changes and the separate 8028 platform API proposal do not change this
application's SIP-based runtime contract.

New event publishers send schema version 2, including calls that end before menu
selection. Missing-version legacy JSON events retain credit compatibility.
Deploy the compatible lead-service before the new publisher and IVR; the new
publisher must not be paired with the old greeting-only image for normal traffic.

## Durable recording and event spools

Provision persistent, writable storage for:

- FreeSWITCH `RECORDING_SPOOL_DIR` (default `/var/lib/telephony/recordings`). The
  recorder and upload helper use this directory inside the same container.
- Event publisher `ESL_SPOOL_DIR` (default `spool` relative to its working directory).
  Every accepted event is persisted before entering the bounded HTTP queue.

The application does not require FreeSWITCH's filesystem to be mounted into the
event-publisher or lead-service containers.

Configure on FreeSWITCH:

- `RECORDING_RELAY_URL`: the internal telephony lead-service base URL, default
  `http://lead-service:8080`.
- `RECORDING_UPLOAD_TOKEN`: a nonempty upload credential shared with the internal
  lead-service. This is separate from the ESL password and central API key.
- `RECORDING_SPOOL_RETRY_SECONDS`: retry scan interval, default 30 seconds.
- `RECORDING_UPLOAD_TIMEOUT_SECONDS`: total time allowed for one relay attempt, default 360 seconds.
  coordinate it with the central request timeout and the expected recording size.
- `RECORDING_AUDIO_THRESHOLD`: adjustable input-energy threshold, default 200.
  The existing `GRIEVANCE_AUDIO_THRESHOLD` setting remains the fallback.
- `CREDIT_RECORDING_ENABLED`: defaults to `false` for the existing JSON credit
  flow. Set to `true` after supplying the four credit recording prompts and
  confirming the central Leads API supports the multipart credit contract.
- `TELEPHONY_IVR_ROOT`: packaged IVR root, default `/opt/telephony/ivr`.

The upload helper sends multipart `metadata` and `recording` parts to
`PUT /api/v1/recordings/{recordingId}`, using `Authorization: Bearer <token>`.
The internal service selects delivery by service ID. It sends grievances to
`GRIEVANCE_REGISTRY_URL` and completed credit recordings to `LEAD_REGISTRY_URL`
under the proposed credit contract in [central-lead-api.md](central-lead-api.md).
Both routes send the WAV as `file`. The central API owns audio storage.

Recordings become eligible for transfer only after their WAV has closed and a
ready manifest has been written. Failed uploads remain in the source spool.
The source is deleted only after a matching successful relay acknowledgement.
Completed silent credit and grievance recordings carry `NO_SPEECH` and are
delivered with their WAV audio.
Failed capture, interrupted files and rejected metadata require investigation;
they must not be relabelled as successful silence.

Monitor free spool space, upload failures, waiting recordings, failed JSON
deliveries and ESL disconnects. Preserve failed/pending files during restarts and
image upgrades. Completed audio is retained permanently by the central lead
service according to that service's storage and retention policy.

ESL has no event replay protocol. Persistent spooling protects events already
received and written successfully; it cannot recover events emitted while the
publisher is disconnected or its storage cannot be written. Alert on these
conditions and use carrier/FreeSWITCH call records to reconcile gaps.

## Internal lead-service and central acceptance

Configure `DB_URL`, `DB_USER`, `DB_PASSWORD`, `RECORDING_UPLOAD_TOKEN`,
`LEAD_REGISTRY_URL` (including `/leads/v1/initiate`) and
`GRIEVANCE_REGISTRY_URL` (including `/grievance/v1/create`). Each URL needs an
`http://` or `https://` scheme. Configure separate optional API key headers and
values for the two endpoints as documented in the [API contract](central-lead-api.md).
Use staging endpoints during testing.
`RECORDING_UPLOAD_READ_TIMEOUT_SECONDS` controls the central recording response
timeout (default 300 seconds). Align the uploader and proxy timeouts with it.

The recording endpoint fails closed when its upload token is unset. Multipart
input is disk-backed and permits long recordings. Configure writable temporary
disk and matching request/time limits in any reverse proxy; do not allow an
unnoticed proxy default to reject every long upload. Restrict the endpoint to the
application network in addition to bearer authentication.

The outbound grievance intake caps audio at 10 MB, with the same proposed limit
for credit. Telephony retains larger files and returns `413` to the uploader.
The relay acknowledges a recording after the central API returns a
service-specific stored-audio receipt and Telephony commits that receipt.
Confirm the central API deduplicates retries by `Idempotency-Key`.

## Database migration

Flyway owns schema changes; Hibernate validates the resulting schema. V1 models
the deployed `68e32b9` entities, and V2 adds service/recording/dispatch tracking.
Existing nonempty Hibernate-managed databases are baselined at V1 and then receive
V2. New databases run both migrations. Do not apply the older stashed IVR baseline
scripts: they assumed columns absent from the deployed application schema.

Back up the database, test the migration against a disposable copy, and review
the result before upgrading a live deployment. Database and image rollback are
separate operations; changing an image does not remove new schema columns.

## Verification and go-live gates

1. Run Maven verification for both Java applications, FreeSWITCH Lua state-machine
   tests, Python uploader/asset tests, and PostgreSQL migration/integration tests.
2. Build all three images. The FreeSWITCH image must contain `mod_lua` and its
   Python/curl runtime dependencies.
3. Supply all approved bilingual audio listed in the asset manifest. Run the asset
   validator; the runtime entrypoint refuses to accept calls with missing prompts.
4. Confirm the JSON lead route and multipart grievance route accept the expected
   requests, deduplicate retries and handle general callbacks correctly. Before
   enabling credit recording, verify multipart credit acceptance and the four
   new prompts with `CREDIT_RECORDING_ENABLED=true`.
5. Make staging SIP calls for both languages; verify menus, callers/dialled numbers,
   long speech, quiet speech/background noise, initial silence, # and early hangup.
6. Interrupt central connectivity and restart containers. Confirm pending audio and
   events replay successfully and that no accepted submission is created twice.

The approved voice assets, actual SIP interoperation, and central S3/routing work
are production release gates, not properties proven by mocked local tests.
The deployed `freeswitch` branch and the live AWS environment remain unchanged by
development on `dev`. Keep `freeswitch-ivr` available until the required assets and
functionality have been validated and infrastructure no longer depends on it.

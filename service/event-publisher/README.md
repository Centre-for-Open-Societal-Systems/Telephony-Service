# Event publisher

This service observes FreeSWITCH's inbound Event Socket and forwards call metadata
to the internal telephony lead-service. It does not control the IVR or handle audio
uploads. FreeSWITCH's recording helper sends recordings directly to lead-service.

The subscription includes `CHANNEL_CREATE`, `CHANNEL_ANSWER`,
`CHANNEL_HANGUP_COMPLETE`, and `HEARTBEAT`. Heartbeats keep idle connection health
observable. Authentication, subscription and reads have deadlines; reconnects use
fresh sockets. Socket shutdown never waits for an ESL `exit` reply.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `FREESWITCH_ESL_HOST` | `127.0.0.1` | FreeSWITCH Event Socket host |
| `FREESWITCH_ESL_PORT` | `8021` | Event Socket TCP port |
| `FREESWITCH_ESL_PASSWORD` | empty | Required Event Socket password |
| `FREESWITCH_ESL_CONNECT_TIMEOUT_SECONDS` | `10` | TCP and handshake read timeout |
| `FREESWITCH_ESL_RECONNECT_INTERVAL_MS` | `10000` | Connection watchdog interval |
| `FREESWITCH_ESL_READ_TIMEOUT_SECONDS` | `45` | Maximum idle/incomplete-frame wait; must exceed FreeSWITCH's heartbeat interval |
| `FREESWITCH_ESL_CONTEXTS` | `public` | Comma-separated inbound caller contexts |
| `ESL_SPOOL_DIR` | `spool` | Persistent event spool directory |
| `ESL_SPOOL_RETRY_INTERVAL_MS` | `30000` | Spool replay interval |
| `LEAD_SERVICE_URL` | `http://lead-service:8080` | Internal telephony lead-service base URL |
| `LEAD_SERVICE_MAX_RETRIES` | `3` | HTTP attempts per delivery pass |
| `LEAD_SERVICE_RETRY_DELAY_MS` | `1000` | Delay between HTTP attempts |
| `LEAD_SERVICE_DISPATCH_QUEUE_CAPACITY` | `100` | In-memory work queue capacity; overflow stays on disk |

Mount `ESL_SPOOL_DIR` on persistent storage in Telephony-Infrastructure. Every
accepted event is written and atomically published to that directory before HTTP
delivery is queued. A successful HTTP response permits deleting that event;
failures remain for scheduled replay. Empty or malformed entries are retained
and logged for repair rather than discarded. Four delivery workers use a bounded
queue, and shutdown drains active work while leaving undelivered events on disk.

## Event contract

`POST /api/v1/call-events` carries `schemaVersion`, `eventType`, `uniqueId`,
caller/dialled numbers, original event timestamp, context, `serviceId`,
`submissionType`, `ivrLanguage`, `callbackReason`, `voiceStatus`, `captureStatus`,
`captureError`, `finishReason`, `recordingId`, `serviceData`, and `rawHeaders`.
The original DID comes from `lead_did`, before internal extension transfers.
Unknown service IDs and raw headers are forwarded unchanged; the lead-service
validates and routes them. Malformed `service_data` is kept in raw headers and
mapped to an empty object so it cannot prevent call auditing.

New publisher events use schema version 2 even if the caller hangs up before
menu variables are set. An unselected service is `null`, not implicitly credit.
Only an explicit `telephony_schema_version=1` channel variable enables the legacy
contract. Deploy the compatible lead-service before the new publisher/IVR so
early hangups are handled under the intended callback policy.

The HTTP management server is on port 8080. There is no outbound ESL listener
on port 8084; provider-facing SIP/RTP endpoints stay with FreeSWITCH.

## Verification

Run `mvn -f service/event-publisher/pom.xml test`. Tests cover fragmented ESL
frames, authentication/read timeouts, reconnects, duplicate-subscription
prevention, service metadata mapping, durable replay, queue overflow and shutdown.

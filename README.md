# Telephony Service

Telephony Service receives inbound SIP calls, runs interactive voice response
(IVR) flows in FreeSWITCH, and delivers call outcomes and optional recordings to
configured HTTP APIs. Call flows share language selection, menu handling, and
recording utilities. Each service owns its prompts and call-specific behavior.

Start with the [setup guide](SETUP.md) to bring up a private local instance,
place a test call, and check the results in PostgreSQL.

## How it works

1. **FreeSWITCH answers the call.** The SIP profile receives the call and RTP
   media. The public dialplan starts the Lua IVR, which plays prompts, reads
   keypad input, and invokes the selected service. An unselected call can be
   captured for callback.
2. **The event publisher captures call metadata.** It connects to FreeSWITCH
   over the inbound Event Socket on TCP 8021, observes call events, and
   forwards normalized JSON to the internal lead service. The publisher keeps
   a local spool for events that have reached it and still need delivery.
3. **The internal lead service audits and routes submissions.** It records
   events and processing state in PostgreSQL, validates the final call outcome,
   and sends metadata-only submissions to the configured JSON API.
4. **Recordings use a separate upload path.** FreeSWITCH sends finalized WAV
   files and metadata directly to the internal lead service. That service
   relays multipart requests to the recording API. FreeSWITCH keeps its source
   file until it receives a matching acceptance receipt. The downstream API
   owns durable storage for accepted recordings.

## Repository layout

| Path | Responsibility |
| --- | --- |
| [`freeswitch/`](freeswitch/README.md) | SIP configuration, dialplan, IVR assets, and recording transfer |
| [`freeswitch/ivr/shared/`](freeswitch/ivr/shared/) | Common prompt, menu, and recording utilities |
| [`freeswitch/ivr/registry.lua`](freeswitch/ivr/registry.lua) | Keypad options and corresponding service modules |
| [`freeswitch/ivr/services/`](freeswitch/ivr/services/) | Service-specific flows and language assets |
| [`service/event-publisher/`](service/event-publisher/README.md) | Event Socket connection, call event mapping, and delivery |
| [`service/lead-service/`](service/lead-service/README.md) | Intake APIs, validation, PostgreSQL migrations, and downstream delivery |
| [`docs/`](docs/) | Runtime integration notes and downstream API contract |

## Extend a call flow

Use the [service template](freeswitch/ivr/templates/service/) to start a module
under `freeswitch/ivr/services/`. Implement its behavior and prompts, add its
menu entry to the registry, and update [the asset manifest](freeswitch/ivr/assets.json).
Coordinate any new submission type, validation rule, or destination with the
lead-service and downstream contract. Test language and keypad selection,
timeouts, caller hangups, and delivery for the new service.

## Development and release

| Branch | Purpose |
| --- | --- |
| [`main`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/main) | Project overview and organization sync |
| [`develop`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop) | Application development |
| [`staging`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/staging) | Integration and release validation |
| [`freeswitch`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/freeswitch) | Deployed greeting-only baseline |

Use the [setup guide](SETUP.md) for local builds, automated tests, and SIP
smoke tests. Use the [API contract](docs/central-lead-api.md) when integrating
a downstream receiver and the [runtime notes](docs/runtime-integration.md)
when configuring a deployment.

[Telephony-Infrastructure](https://github.com/A5HW1NRA7AN/Telephony-Infrastructure)
manages the application images at runtime, including networking, secrets,
persistent volumes, and deployment automation.

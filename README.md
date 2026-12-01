# Telephony Service

Telephony Service turns inbound phone calls into structured events and
submissions that other applications can consume over HTTP. FreeSWITCH accepts
calls from a SIP provider or a compatible test client, plays audio prompts,
and runs the configured call flow. Two Java services observe call activity,
record what happened, and deliver submissions to the configured destination.

Application source lives on the application branches. This fork's default
branch is the project overview and the branch used to sync with the
[organization repository](https://github.com/Centre-for-Open-Societal-Systems/Telephony-Service).

## Choose a branch

| Branch | When to use it | Start here |
| --- | --- | --- |
| [`main`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/main) | Get oriented and follow the organization repository | This README |
| [`develop`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop) | Work on the application, call flows, and service integrations | [Setup guide](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/develop/SETUP.md) |
| [`staging`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/staging) | Validate the application together with a test SIP connection and downstream APIs | [Setup guide](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/staging/SETUP.md) |
| [`freeswitch`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/freeswitch) | Inspect or build the deployed greeting-only baseline | [Baseline README](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/freeswitch/README.md) |

## How a call moves through the system

```mermaid
flowchart LR
    Peer["SIP provider or test client"] <-->|"SIP and RTP"| FS["FreeSWITCH"]
    FS -->|"Call events over Event Socket"| EP["Event publisher"]
    EP -->|"Call metadata over HTTP"| Intake["Telephony lead service"]
    FS -->|"Finalized WAV over HTTP, where supported"| Intake
    Intake -->|"Audit and delivery state"| DB[("PostgreSQL")]
    Intake -->|"JSON or multipart HTTP"| API["Downstream API"]
```

1. **Receive the call.** The SIP connection establishes the call and describes
   the media session. RTP carries the voice audio. FreeSWITCH matches the
   inbound call to a dialplan and answers it.
2. **Run the call flow.** The deployed baseline plays a greeting. The modular
   version can play prompts, accept keypad input, select a service, and
   optionally record a message. A call that ends before a service is selected
   can still produce a callback submission.
3. **Capture what happened.** The event publisher receives lifecycle events over
   the FreeSWITCH Event Socket. It sends call metadata such as the call ID,
   caller and dialled numbers, and menu outcome to the internal lead service.
   The branch determines which events are collected and which process opens
   the Event Socket connection.
4. **Persist and deliver the result.** The internal lead service audits events
   in PostgreSQL and determines what, if anything, to submit. It sends JSON
   for metadata-only submissions. On branches with recording support,
   FreeSWITCH uploads the finalized WAV separately to the internal lead service,
   which relays it with metadata as a multipart request. The downstream API
   owns business routing and durable storage of accepted recordings.

## Where the code lives

The links below use `develop` to show the current application layout.

| Path | What to look for |
| --- | --- |
| [`freeswitch/`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/freeswitch) | SIP configuration, XML dialplan, Lua call flow, prompt assets, and recording upload |
| [`freeswitch/ivr/`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/freeswitch/ivr) | Shared menu and recording logic, the service registry, individual service modules, and a starter template |
| [`service/event-publisher/`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/service/event-publisher) | Event Socket connection, event mapping, and delivery to the internal lead service |
| [`service/lead-service/`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/service/lead-service) | HTTP intake, PostgreSQL schema, submission validation, and downstream API delivery |
| [`docs/`](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/docs) | API contract and runtime integration requirements |

## Get started

Use the setup guide for your chosen branch. It explains how to run the
application and PostgreSQL locally, make a test call from a private network,
inspect the resulting events, and optionally verify delivery against a test API.
The Java services use JDK 17 and Maven. FreeSWITCH includes Lua call flows and
Python tooling for asset checks and recording uploads.

If you are extending a call flow, start with the
[service template](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop/freeswitch/ivr/templates/service)
and the [FreeSWITCH guide](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/develop/freeswitch/README.md).
If you are integrating an API, start with the
[downstream API contract](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/develop/docs/central-lead-api.md).

## Runtime and deployment

This repository owns the application images, call handling, internal service
interfaces, and database migrations on the current application branches.
Runtime configuration comes through environment variables for SIP and media
addresses, service URLs, database access, credentials, and spool locations.
Advertise a SIP and media address that the calling peer can reach. Keep the
Event Socket, database, and internal HTTP endpoints on the application network.

[Telephony-Infrastructure](https://github.com/A5HW1NRA7AN/Telephony-Infrastructure)
owns provisioning, network placement, secret injection, and deployment
automation. When preparing a release, use the
[runtime integration notes](https://github.com/A5HW1NRA7AN/Telephony-Service/blob/develop/docs/runtime-integration.md)
to check component compatibility, persistent storage, and service connectivity.

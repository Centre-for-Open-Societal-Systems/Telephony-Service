# Telephony Service

This branch contains the deployed greeting-only FreeSWITCH baseline for
inbound SIP calls. FreeSWITCH answers the call and plays an audio prompt. The
application services capture call metadata and use the hangup event to create
a submission for the configured HTTP API.

For the modular IVR and recording flow, use the
[development branch](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/develop)
or the [staging branch](https://github.com/A5HW1NRA7AN/Telephony-Service/tree/staging).

## How it works

1. A SIP provider or compatible client reaches the FreeSWITCH SIP profile.
   The [public dialplan](freeswitch/conf/dialplan/public.xml) answers, plays the
   packaged greeting, and connects the call to the event publisher using an
   outbound Event Socket.
2. The event publisher listens for the FreeSWITCH connection on TCP 8084. It
   handles answer and hangup events and forwards the mapped JSON payload to
   the internal lead service.
3. The lead service audits events in PostgreSQL. An eligible hangup produces a
   submission for the configured HTTP API. If the API URL is empty, the lead
   service keeps the result in the database for inspection.

## Repository layout

| Path | Responsibility |
| --- | --- |
| [`freeswitch/`](freeswitch/) | FreeSWITCH image, SIP profile, dialplan, and greeting audio |
| [`service/event-publisher/`](service/event-publisher/) | Outbound Event Socket listener and call event delivery |
| [`service/lead-service/`](service/lead-service/) | Call event intake, persistence, and downstream JSON delivery |

## Build and verify

Run these commands from the repository root with JDK 17, Maven, and Docker.

```sh
mvn -f service/event-publisher/pom.xml verify
mvn -f service/lead-service/pom.xml verify
docker build -t telephony-freeswitch:baseline freeswitch
docker build -t telephony-event-publisher:baseline service/event-publisher
docker build -t telephony-lead-service:baseline service/lead-service
```

The baseline uses the outbound Event Socket flow described here. Run the
FreeSWITCH, publisher, and lead-service images from this branch together.

## Runtime configuration

| Component | What to configure |
| --- | --- |
| FreeSWITCH | Set `EXTERNAL_IP` to the address reachable for SIP and RTP. Set `FREESWITCH_ESL_PASSWORD` for the local Event Socket and `EVENT_PUBLISHER_TARGET` to the reachable publisher address, for example `event-publisher:8084` on a shared container network. |
| Event publisher | Set `LEAD_SERVICE_URL` to the internal lead-service base URL. Keep its TCP 8084 listener private. |
| Lead service | Set `DB_URL`, `DB_USER`, and `DB_PASSWORD` for PostgreSQL. Set `LEAD_CONTEXT` to include `public` for the packaged dialplan. Set `LEAD_REGISTRY_URL` to the full JSON destination and provide `LEAD_REGISTRY_API_KEY_HEADER` and `LEAD_REGISTRY_API_KEY_VALUE` if the API requires them. |

Use a test SIP peer and a test API to check the greeting, the call's answer
and hangup events, the audit record, and the final HTTP delivery. The two Java
services expose `/actuator/health` on their internal HTTP port 8080.

[Telephony-Infrastructure](https://github.com/A5HW1NRA7AN/Telephony-Infrastructure)
manages provisioning, runtime settings, and rollout for the selected branch.

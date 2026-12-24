# Set up Telephony Service

Use this guide on `develop` or `staging` to build the application, run a local
stack, and verify calls and submissions. The local stack uses a private SIP
test client and starts with both downstream API destinations disabled.

## 1. Check out the application

You need Git and Docker with the Compose plugin. Install Python 3 and OpenSSL
for local setup. To run the checks directly on your machine, also install
JDK 17, Maven, and a Lua interpreter.

Clone the branch you want to test. Use `staging` in place of `develop` for
release validation. Run the remaining commands from the repository root.

```sh
git clone --branch develop https://github.com/A5HW1NRA7AN/Telephony-Service.git
cd Telephony-Service
```

Check that the packaged prompts are present and valid before starting
FreeSWITCH. Prompt replacements should follow the
[FreeSWITCH audio guide](freeswitch/README.md).

```sh
python3 freeswitch/tools/validate_assets.py
```

## 2. Prepare a private local stack

Use a private IPv4 address assigned to your Docker host and reachable by
your softphone. The example address below is a placeholder. Replace it with
your host's address before running the command. Docker binds SIP and RTP to
that address. Use a trusted local network and keep router port forwarding disabled.

Keep the Compose file, credentials, and FreeSWITCH override in the ignored
`.runtime/quickstart/` directory. This creates credentials once so the database
and spools can be used again after restarting.

```sh
mkdir -p .runtime/quickstart
(
  umask 077
  if [ ! -e .runtime/quickstart/local.env ]; then
    cat > .runtime/quickstart/local.env <<ENV
QUICKSTART_SIP_IP=192.168.1.50
QUICKSTART_DB_PASSWORD=$(openssl rand -hex 24)
QUICKSTART_ESL_PASSWORD=$(openssl rand -hex 24)
QUICKSTART_UPLOAD_TOKEN=$(openssl rand -hex 24)
ENV
  fi
  if [ ! -e .runtime/quickstart/destinations.env ]; then
    cat > .runtime/quickstart/destinations.env <<'ENV'
LEAD_REGISTRY_URL=
GRIEVANCE_REGISTRY_URL=
ENV
  fi
)
```

Create a local FreeSWITCH override. A narrow RTP range makes the local Docker
port mapping manageable. The test SIP profile advertises the specified host
address to clients outside the container network.

```sh
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET

tree = ET.parse("freeswitch/conf/freeswitch.xml")
section = tree.find("./section[@name='configuration']")
switch = ET.SubElement(section, "configuration", name="switch.conf")
settings = ET.SubElement(switch, "settings")
ET.SubElement(settings, "param", name="rtp-start-port", value="16384")
ET.SubElement(settings, "param", name="rtp-end-port", value="16446")

lists = section.find("./configuration[@name='acl.conf']/network-lists")
ET.SubElement(lists, "list", name="quickstart_nat", default="deny")
sofia = section.find("./configuration[@name='sofia.conf']")
profile = sofia.find("./profiles/profile[@name='external']/settings")
ET.SubElement(profile, "param", name="local-network-acl", value="quickstart_nat")

tree.write(Path(".runtime/quickstart/freeswitch.xml"), encoding="utf-8", xml_declaration=True)
PY
```

Save the following as `.runtime/quickstart/compose.yaml`. It builds the three
application images from this checkout and runs PostgreSQL 16. The example
selects `linux/amd64` for the application images so it also works with Docker
emulation on ARM hosts. The database and both spools use named volumes.

```yaml
name: telephony-quickstart

services:
  postgres:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: telephony
      POSTGRES_USER: telephony
      POSTGRES_PASSWORD: ${QUICKSTART_DB_PASSWORD:?}
    ports:
      - "127.0.0.1:15432:5432"
    volumes:
      - pg-data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD", "pg_isready", "-h", "127.0.0.1", "-U", "telephony", "-d", "telephony"]
      interval: 3s
      timeout: 2s
      retries: 15

  lead-service:
    build: ../../service/lead-service
    platform: linux/amd64
    env_file:
      - ./destinations.env
    environment:
      DB_URL: jdbc:postgresql://postgres:5432/telephony
      DB_USER: telephony
      DB_PASSWORD: ${QUICKSTART_DB_PASSWORD:?}
      RECORDING_UPLOAD_TOKEN: ${QUICKSTART_UPLOAD_TOKEN:?}
    ports:
      - "127.0.0.1:18081:8080"
    depends_on:
      postgres:
        condition: service_healthy

  event-publisher:
    build: ../../service/event-publisher
    platform: linux/amd64
    environment:
      FREESWITCH_ESL_HOST: freeswitch
      FREESWITCH_ESL_PASSWORD: ${QUICKSTART_ESL_PASSWORD:?}
      LEAD_SERVICE_URL: http://lead-service:8080
      ESL_SPOOL_DIR: /var/lib/telephony/events
    ports:
      - "127.0.0.1:18082:8080"
    volumes:
      - events:/var/lib/telephony/events

  freeswitch:
    build: ../../freeswitch
    platform: linux/amd64
    environment:
      EXTERNAL_IP: ${QUICKSTART_SIP_IP:?}
      FREESWITCH_ESL_PASSWORD: ${QUICKSTART_ESL_PASSWORD:?}
      RECORDING_UPLOAD_TOKEN: ${QUICKSTART_UPLOAD_TOKEN:?}
      CREDIT_RECORDING_ENABLED: ${CREDIT_RECORDING_ENABLED:-false}
    ports:
      - "${QUICKSTART_SIP_IP:?}:5060:5060/udp"
      - "${QUICKSTART_SIP_IP:?}:16384-16447:16384-16447/udp"
    volumes:
      - recordings:/var/lib/telephony/recordings
      - ./freeswitch.xml:/etc/freeswitch/freeswitch.xml:ro

volumes:
  pg-data:
  events:
  recordings:
```

## 3. Start and check the services

The `dc` helper uses the quickstart environment file. Define it again if you
open a new terminal. FreeSWITCH and the event publisher can start while the
lead service is finishing its database migrations. Wait for both HTTP health
checks to report `UP` before making a test call.

```sh
dc() {
  docker compose --env-file .runtime/quickstart/local.env \
    --file .runtime/quickstart/compose.yaml "$@"
}

dc config --quiet
dc up -d --build
dc ps
curl -fsS http://127.0.0.1:18081/actuator/health
curl -fsS http://127.0.0.1:18082/actuator/health
dc logs --tail=100 event-publisher
```

Confirm the publisher connected and subscribed to FreeSWITCH. HTTP health
confirms the Java process is up. The publisher logs confirm the Event Socket
connection.

## 4. Place local test calls

Use a softphone that supports direct SIP calls without registration. Set a
valid synthetic caller number in international format, such as
`+12025550123`. Call `sip:1000@192.168.1.50:5060`, replacing the address
with your Docker host's private IP. Use UDP, a G.711 codec (PCMU or PCMA), and
RTP telephone-event DTMF (RFC 4733, often labelled RFC 2833 in softphones).

Run the following calls using test numbers and audio.

| Call | Expected result |
| --- | --- |
| Select a language and a non-recording option | The selected flow plays and the final call event produces a JSON submission. |
| Wait through the menu reminders without entering a digit, or hang up before selecting a service | The final call event records a callback reason for a valid caller number. |
| Select the recording option, speak, then hang up | FreeSWITCH finalizes a WAV. The lead service receives call metadata and the recording uploader attempts delivery. |
| Select the recording option and remain silent | FreeSWITCH plays the retry prompt, ends the call after the grace period, and finalizes a WAV tagged `NO_SPEECH`. |

The English and Amharic credit recording prompts are included in the checkout.
To exercise recorded credit calls, set `CREDIT_RECORDING_ENABLED=true` in
`.runtime/quickstart/local.env`, validate the prompts, then rebuild and recreate
FreeSWITCH. See the [credit service guide](freeswitch/ivr/services/access-to-credit/README.md)
for the prompt paths and call behavior.

```sh
CREDIT_RECORDING_ENABLED=true python3 freeswitch/tools/validate_assets.py
dc up -d --build freeswitch
```

Select credit after either language selection. Test speech followed by hangup,
`#`, or five seconds of silence, and a silent call after the warning. Also
hang up during the introduction to confirm JSON fallback. Use a local receiver
or a staging Leads API that accepts the documented multipart credit contract.

Inspect the latest audit and submission rows from the local database.

```sh
dc exec -T postgres psql -U telephony -d telephony <<'SQL'
SELECT event_type, service_id, ivr_language, audit_flag
FROM call_event_log
ORDER BY received_at DESC LIMIT 10;

SELECT submission_type, processing_status, callback_reason, voice_status,
       finish_reason, normalized_lead_payload->>'captureStatus' AS capture_status
FROM telephony_call_lead_ingest_log
ORDER BY created_at DESC LIMIT 10;
SQL
dc exec freeswitch ls -l /var/lib/telephony/recordings
```

With the destination URLs empty, eligible JSON submissions should reach
`SKIPPED_NO_REGISTRY_URL`. A valid recording should remain in the FreeSWITCH
spool awaiting delivery. An unset recording destination returns HTTP 503 to
the uploader. These checks confirm local call handling, event intake, and
recording capture. Use the next step to confirm downstream acceptance.

## 5. Verify downstream delivery

For staging or a full local delivery check, put the two test endpoint URLs in
`.runtime/quickstart/destinations.env`. Use complete URLs, including the
scheme and endpoint path. See the [API contract](docs/central-lead-api.md)
for the paths, optional API key variables, formats, and expected receipts.
Addresses in this file must be reachable from the lead-service container.

Apply the configuration and place new test calls.

```sh
dc up -d --force-recreate lead-service
dc logs --tail=100 lead-service
```

Check that eligible submissions reach `SENT` in the database. Verify that
the test API received the JSON or stored the uploaded WAV as expected.
FreeSWITCH removes the local WAV after receiving a matching success receipt.
Pending local recordings can retry once a destination is available, so use
only test recordings in this stack.

## 6. Run automated checks

Run these commands from the repository root.

```sh
mvn -f service/event-publisher/pom.xml verify
mvn -f service/lead-service/pom.xml verify
lua freeswitch/tests/call_flow_test.lua
python3 -m unittest discover -s freeswitch/tests -v
python3 freeswitch/tools/validate_assets.py
```

The lead-service PostgreSQL migration and HTTP integration tests run when
`TEST_DATABASE_URL` is set. They create isolated schemas and exercise the
downstream contract against an in-process HTTP receiver. After starting the
local stack, use its disposable database to run those tests.

```sh
(
  . .runtime/quickstart/local.env
  TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:15432/telephony \
    TEST_DATABASE_USER=telephony \
    TEST_DATABASE_PASSWORD="$QUICKSTART_DB_PASSWORD" \
    mvn -f service/lead-service/pom.xml verify
)
```

## Troubleshooting and shutdown

| Symptom | Check |
| --- | --- |
| SIP connects but audio is silent | Confirm both peers can reach the advertised address and that UDP ports 16384–16447 are available on the test host. |
| Keypad selection has no effect | Check that the softphone sends RTP telephone-event DTMF and that the call negotiated PCMU or PCMA. |
| A call answers but no audit row appears | Check publisher logs for Event Socket authentication, context filtering, and HTTP delivery. A withheld or invalid caller may be audited without a submission. |
| A completed recording stays in the spool | Check the relay token, test endpoint URL, and response receipt. Use FreeSWITCH and lead-service logs to distinguish connection failures from rejected uploads. |
| Docker reports an address or port is in use | Check that `QUICKSTART_SIP_IP` belongs to the Docker host and stop any prior local SIP test stack before using the same ports. |

Stop the stack with `dc down`. Docker keeps its PostgreSQL, event, and
recording volumes for the next run.

For shared environments, configure networking, secrets, health checks, and
persistent volumes through
[Telephony-Infrastructure](https://github.com/A5HW1NRA7AN/Telephony-Infrastructure).
Use the [runtime integration notes](docs/runtime-integration.md) for the full
environment variable list, component compatibility, and release checks.

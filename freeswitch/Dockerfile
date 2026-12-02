FROM ghcr.io/patrickbaus/freeswitch-docker:master

RUN apk add --no-cache python3 curl ca-certificates \
    && test -n "$(find /usr/lib /usr/local/lib -name mod_lua.so -print -quit)"

# Drop the stock configuration entirely -- this image ships its own.
RUN rm -rf /etc/freeswitch/*

# Provider-independent configuration and the modular IVR entrypoint.
COPY conf/freeswitch.xml /etc/freeswitch/freeswitch.xml
COPY conf/dialplan/      /etc/freeswitch/dialplan/

# Missing approved voice assets are reported at startup; no voice is synthesized.
COPY ivr/ /opt/telephony/ivr/
COPY tools/ /opt/telephony/tools/
RUN python3 /opt/telephony/tools/validate_assets.py --root /opt/telephony/ivr --allow-missing

# Environment consumed by conf/freeswitch.xml via X-PRE-PROCESS env-set.
# EXTERNAL_IP and FREESWITCH_ESL_PASSWORD have no safe default and must be
# supplied at runtime. Event capture observes inbound ESL independently of menus.
ENV ESL_LISTEN_IP=0.0.0.0 \
    TELEPHONY_IVR_ROOT=/opt/telephony/ivr \
    RECORDING_SPOOL_DIR=/var/lib/telephony/recordings \
    RECORDING_RELAY_URL=http://lead-service:8080

# SIP UDP/TCP, and the Event Socket listener
EXPOSE 5060/udp 5060/tcp
EXPOSE 8021/tcp

HEALTHCHECK --interval=15s --timeout=5s \
    CMD host="$ESL_LISTEN_IP"; case "$host" in 0.0.0.0) host=127.0.0.1;; esac; fs_cli -H "$host" -P 8021 -p "$FREESWITCH_ESL_PASSWORD" -x status | grep -q '^UP'

ENTRYPOINT ["python3", "/opt/telephony/tools/entrypoint.py"]
CMD ["freeswitch", "-nonat", "-nc", "-nf"]

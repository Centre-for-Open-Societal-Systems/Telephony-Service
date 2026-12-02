FROM ghcr.io/patrickbaus/freeswitch-docker:master

# Drop the stock configuration entirely -- this image ships its own.
RUN rm -rf /etc/freeswitch/*

# FreeSWITCH configuration and the missed-call call flow.
COPY conf/freeswitch.xml /etc/freeswitch/freeswitch.xml
COPY conf/dialplan/      /etc/freeswitch/dialplan/

# Greeting prompt, referenced by absolute path from the dialplan.
RUN mkdir -p /usr/share/freeswitch/sounds/custom
COPY audio/*.wav /usr/share/freeswitch/sounds/custom/

# Environment consumed by conf/freeswitch.xml via X-PRE-PROCESS env-set.
# EXTERNAL_IP and FREESWITCH_ESL_PASSWORD have no safe default and must be
# supplied at run time; EVENT_PUBLISHER_TARGET defaults to the compose layout.
ENV EVENT_PUBLISHER_TARGET=127.0.0.1:8084

# SIP UDP/TCP, and the Event Socket listener
EXPOSE 5060/udp 5060/tcp
EXPOSE 8021/tcp

CMD ["freeswitch", "-nonat", "-ncwait", "-c"]

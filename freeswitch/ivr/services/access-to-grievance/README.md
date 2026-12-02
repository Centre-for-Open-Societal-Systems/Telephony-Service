# Access to Grievance

Digit `2` selects `access-to-grievance` and sets `RECORDED_GRIEVANCE`. The
module plays instructions and a beep before recording caller audio. A caller
can finish with the pound key or by hanging up.

If the caller remains silent for five seconds, the call plays one warning and
waits another five seconds after the warning. Speech can interrupt the warning.
Once speech is detected, five continuous seconds of silence ends the call.
A finalized silent WAV is sent with `voiceStatus=NO_SPEECH`. A call ending before
capture starts is audited separately. See [the prompt manifest](../../assets.json)
for the three audio files required in each language.

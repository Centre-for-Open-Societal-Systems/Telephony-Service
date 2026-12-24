local M = {}
M.root = os.getenv("TELEPHONY_IVR_ROOT") or "/opt/telephony/ivr"
M.spool = os.getenv("RECORDING_SPOOL_DIR") or "/var/lib/telephony/recordings"
M.menu_timeout_ms = 10000
M.menu_attempts = 3 -- Initial prompt, then two reminders.
M.initial_silence_ms = 5000
M.final_silence_ms = 5000
M.warning_grace_ms = 5000
M.credit_recording_enabled = os.getenv("CREDIT_RECORDING_ENABLED") == "true"
M.energy_threshold = tonumber(os.getenv("RECORDING_AUDIO_THRESHOLD"))
    or tonumber(os.getenv("GRIEVANCE_AUDIO_THRESHOLD")) or 200
M.voice_confirmation_ms = 100

function M.path(relative)
    assert(type(relative) == "string" and not relative:find("..", 1, true) and relative:sub(1, 1) ~= "/", "invalid prompt path")
    return M.root .. "/" .. relative
end

return M

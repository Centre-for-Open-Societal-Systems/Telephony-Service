local config = require("shared.config")
local context = require("shared.context")
local json = require("shared.json")
local prompts = require("shared.prompts")
local M = {}
local recording_realm = "recording"
local finish_extension = "ivr_recording_finish"

local function id(session)
    local value = session:getVariable("recording_id") or session:getVariable("uuid") or ""
    assert(#value == 36 and value:match("^[%x%-]+$"), "recording ID must be a UUID")
    return value
end

local function atomic_manifest(path, metadata)
    local temporary = path .. ".tmp"
    local file, err = io.open(temporary, "wb")
    assert(file, "cannot write recording manifest: " .. tostring(err))
    assert(file:write(json.encode(metadata)))
    assert(file:close())
    assert(os.rename(temporary, path))
end

function M.checkpoint(session)
    atomic_manifest(config.spool .. "/" .. id(session) .. ".active.json", context.metadata(session))
end

-- Called from FreeSWITCH's recording post-process hook, after WAV close. It also
-- runs on caller hangup; the normal dialplan does not have to survive the hangup.
function M.closed(session)
    local uuid = id(session)
    local ready = config.spool .. "/" .. uuid .. ".ready.json"
    local existing = io.open(ready, "rb")
    if existing then existing:close(); return end
    local capture_error = session:getVariable("capture_error")
    local samples = tonumber(session:getVariable("record_samples"))
    local cause = session:getVariable("record_completion_cause")
    local audio = io.open(config.spool .. "/" .. uuid .. ".wav", "rb")
    if audio then audio:close() end
    if not audio or samples == 0 or cause == "uri-failure" or (capture_error and capture_error ~= "") then
        session:setVariable("capture_status", "FAILED")
        if not capture_error or capture_error == "" then
            local reason = not audio and "RECORDING_FILE_MISSING"
                or samples == 0 and "NO_MEDIA_FRAMES" or "RECORDING_WRITE_FAILED"
            session:setVariable("capture_error", reason)
        end
        atomic_manifest(config.spool .. "/" .. uuid .. ".failed.json", context.metadata(session))
        return
    end
    session:setVariable("capture_status", "COMPLETE")
    atomic_manifest(ready, context.metadata(session))
end

function M.finish(session, reason)
    session:setVariable("finish_reason", reason)
    M.checkpoint(session)
    session:execute("clear_digit_action", recording_realm)
    session:execute("stop_record_session", config.spool .. "/" .. id(session) .. ".wav")
    if session:getVariable("capture_status") == "RECORDING" then
        session:setVariable("capture_status", "FAILED")
        session:setVariable("capture_error", "RECORDING_CLOSE_UNCONFIRMED")
        atomic_manifest(config.spool .. "/" .. id(session) .. ".failed.json", context.metadata(session))
    end
    if session:ready() then session:hangup() end
end

local function detector(session, application, arguments, file_playback)
    local result_name = application .. "_timeout"
    session:setVariable(result_name, "")
    session:execute(application, arguments)
    if not session:ready() then return "interrupted" end
    local result = session:getVariable(result_name)
    if result == "false" then return "detected" end
    if result == "true" then return "timeout" end
    if file_playback then return "prompt_finished" end
    error(application .. " returned without a detector result")
end

function M.run(session, introduction_prompt, warning_prompt)
    session:setVariable("voice_status", "NO_SPEECH")
    session:setVariable("capture_status", "NOT_STARTED")
    if not prompts.play(session, introduction_prompt) then return end
    session:execute("gentones", "%(500,0,1000)")
    if not session:ready() then return end

    local uuid = session:getVariable("uuid")
    session:setVariable("recording_id", uuid)
    session:setVariable("finish_reason", "HANGUP")
    session:setVariable("capture_status", "RECORDING")
    session:setVariable("voice_status", "NO_SPEECH")
    session:setVariable("RECORD_READ_ONLY", "true")
    session:setVariable("RECORD_MIN_SEC", "0")
    session:setVariable("record_sample_rate", "8000")
    -- A space invokes the Lua hook synchronously. The :: form queues execution
    -- and can miss the call when recording closes as part of hangup.
    session:setVariable("record_post_process_exec_app", "lua " .. config.root .. "/recording_closed.lua")
    session:setAutoHangup(false) -- A # transfer hands control to the finalizer.
    M.checkpoint(session)
    session:execute("flush_dtmf", "")
    session:execute("bind_digit_action", recording_realm .. ",=#,api:uuid_transfer," .. uuid .. " " .. finish_extension .. " XML public")
    session:execute("digit_action_set_realm", recording_realm)
    session:execute("record_session", config.spool .. "/" .. uuid .. ".wav")
    if not session:ready() then return end
    local audio = io.open(config.spool .. "/" .. uuid .. ".wav", "rb")
    if not audio then
        session:setVariable("capture_error", "RECORDING_START_FAILED")
        M.closed(session)
        session:hangup("NORMAL_TEMPORARY_FAILURE")
        return
    end
    audio:close()

    -- detect_* hit counts are frames, not seconds. Their implementation succeeds
    -- when hits > requested_hits, so subtract one to obtain the requested duration.
    local ptime = tonumber(session:getVariable("rtp_use_codec_ptime")) or 20
    if ptime <= 0 then ptime = 20 end
    local function hits(milliseconds) return math.max(1, math.ceil(milliseconds / ptime) - 1) end
    local threshold = tostring(config.energy_threshold)
    local voice_args = threshold .. " " .. hits(config.voice_confirmation_ms) .. " "
    local silence_args = threshold .. " " .. hits(config.final_silence_ms) .. " 0"
    local warning = config.path(warning_prompt)

    local result = detector(session, "detect_audio", voice_args .. config.initial_silence_ms, false)
    if result == "interrupted" then return end
    if result ~= "detected" then
        -- The optional file is played while listening, so caller speech barges in
        -- and is preserved by the separate continuous caller-only recorder.
        result = detector(session, "detect_audio", voice_args .. "0 " .. warning, true)
        if result == "interrupted" then return end
        if result ~= "detected" then
            -- File EOF ends detect_audio even if its timeout has not elapsed.
            -- A second call gives a full five seconds AFTER the warning finishes.
            result = detector(session, "detect_audio", voice_args .. config.warning_grace_ms, false)
            if result == "interrupted" then return end
        end
    end

    if result == "detected" then
        session:setVariable("voice_status", "SPEECH_DETECTED")
        M.checkpoint(session)
        -- No total duration limit: only a five-second continuous pause, #, or
        -- caller hangup ends the recording once speech has been detected.
        result = detector(session, "detect_silence", silence_args, false)
        if result == "interrupted" then return end
    end
    M.finish(session, "SILENCE_TIMEOUT")
end

return M

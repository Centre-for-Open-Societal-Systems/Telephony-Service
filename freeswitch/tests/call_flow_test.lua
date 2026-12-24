local root = "freeswitch/ivr"
package.path = root .. "/?.lua;" .. package.path

local config = require("shared.config")
local prompts = require("shared.prompts")
local registry = require("registry")
-- Lua's tmpname supplies a private basename; no fixtures are written to the repo.
local scratch = os.tmpname()
os.remove(scratch)
local suffix = scratch:sub(-6):gsub(".", function(char) return ("%02x"):format(char:byte()) end)
local uuid = "ae2292c4-c073-4c58-8aec-" .. suffix
local files = {}
config.spool = os.getenv("TMPDIR") or "/tmp"
local function scratch_path(suffix)
    local path = config.spool .. "/" .. uuid .. suffix
    files[#files + 1] = path
    return path
end
local function cleanup()
    for _, path in ipairs(files) do os.remove(path) end
    files = {}
end

function prompts.play(call, path)
    if not call:ready() then return false end
    call.played[#call.played + 1] = path
    if call.hangup_on_prompt == path then call:hangup() end
    return call:ready()
end

freeswitch = { consoleLog = function(_, message) error(message) end }
local function simulate(keys, detections, hangup_on_prompt, record_start_failed)
    cleanup()
    local call = {
        vars = { uuid = uuid, destination_number = "+251711111111", caller_id_number = "+251911111111",
                 origination_caller_id_number = "public", record_samples = "16000" },
        active = true, played = {}, menus = {}, played_detectors = {},
        hangup_on_prompt = hangup_on_prompt
    }

    function call:getVariable(name) return self.vars[name] end
    function call:setVariable(name, value) self.vars[name] = value end
    function call:ready() return self.active end
    function call:answer() self.answered = true end
    function call:hangup() self.active = false end
    function call:setAutoHangup(_) end
    function call:playAndGetDigits(_, _, tries, timeout, _, audio)
        assert(tries == 1 and timeout == 10000)
        self.menus[#self.menus + 1] = audio
        local digit = table.remove(keys, 1)
        if digit == "HANGUP" then self:hangup(); return "" end
        return digit or ""
    end
    function call:execute(app, args)
        if app == "gentones" then
            self.beeped = args
        elseif app == "record_session" then
            assert(self.beeped == "%(500,0,1000)")
            assert(self.vars.RECORD_READ_ONLY == "true")
            assert(args == scratch_path(".wav"))
            if record_start_failed then return end
            local file = assert(io.open(args, "wb"))
            file:write("recording fixture")
            file:close()
        elseif app == "detect_audio" or app == "detect_silence" then
            self.played_detectors[#self.played_detectors + 1] = args
            local result = assert(table.remove(detections, 1), "unexpected detector")
            if result == "HANGUP" then
                self:hangup()
                dofile(root .. "/recording_closed.lua")
            elseif result == "#" then
                dofile(root .. "/finalize_recording.lua")
            elseif result ~= "PROMPT_DONE" then
                self.vars[app .. "_timeout"] = result
            end
        elseif app == "stop_record_session" then
            assert(self.vars.record_post_process_exec_app:match("^lua "))
            dofile(root .. "/recording_closed.lua")
        elseif app == "bind_digit_action" then
            assert(args == "recording,=#,api:uuid_transfer," .. uuid .. " ivr_recording_finish XML public")
        elseif app == "digit_action_set_realm" or app == "clear_digit_action" then
            assert(args == "recording")
        end
    end

    session = call
    scratch_path(".ready.json")
    scratch_path(".active.json")
    scratch_path(".failed.json")
    dofile(root .. "/main.lua")
    return call
end

local function test()
    config.credit_recording_enabled = false
    local credit = simulate({"2", "1"})
    assert(credit.vars.submission_type == "CREDIT_REQUEST")
    assert(credit.vars.ivr_lang == "AM")
    assert(credit.played[1] == "services/access-to-credit/audio/am/acknowledgement.wav")
    assert(credit.menus[2]:find("access-to-credit/audio/am/menu-option.wav", 1, true))
    assert(credit.menus[2]:find("access-to-grievance/audio/am/menu-option.wav", 1, true))
    assert(not credit:ready())
    assert(credit.vars.capture_status == "NOT_STARTED" and credit.vars.recording_id == nil)

    config.credit_recording_enabled = true
    local credit_audio = "services/access-to-credit/audio/"
    local spoken_credit = simulate({"1", "1"}, {"false", "false"})
    assert(spoken_credit.played[1] == credit_audio .. "en/introduction.wav")
    assert(spoken_credit.vars.submission_type == "CREDIT_REQUEST")
    assert(spoken_credit.vars.service_id == "access-to-credit")
    assert(spoken_credit.vars.capture_status == "COMPLETE")
    assert(spoken_credit.vars.recording_id == uuid)
    assert(spoken_credit.vars.voice_status == "SPEECH_DETECTED")
    assert(spoken_credit.vars.finish_reason == "SILENCE_TIMEOUT")
    assert(spoken_credit.played_detectors[2]:match("249 0$"))

    local silent_credit = simulate({"2", "1"}, {"true", "PROMPT_DONE", "true"})
    assert(silent_credit.played[1] == credit_audio .. "am/introduction.wav")
    assert(silent_credit.played_detectors[2]:find(credit_audio .. "am/no-speech-warning.wav", 1, true))
    assert(silent_credit.played_detectors[1]:match("5000$") and silent_credit.played_detectors[3]:match("5000$"))
    assert(silent_credit.vars.capture_status == "COMPLETE")
    assert(silent_credit.vars.voice_status == "NO_SPEECH" and silent_credit.vars.finish_reason == "SILENCE_TIMEOUT")
    local credit_ready = assert(io.open(scratch_path(".ready.json"), "rb"))
    local credit_payload = credit_ready:read("*a")
    credit_ready:close()
    assert(credit_payload:find('"submissionType":"CREDIT_REQUEST"', 1, true))
    assert(credit_payload:find('"serviceId":"access-to-credit"', 1, true))
    assert(credit_payload:find('"ivrLanguage":"AM"', 1, true))

    local credit_warning_barge = simulate({"1", "1"}, {"true", "false", "#"})
    assert(credit_warning_barge.played_detectors[2]:find(credit_audio .. "en/no-speech-warning.wav", 1, true))
    assert(credit_warning_barge.vars.capture_status == "COMPLETE")
    assert(credit_warning_barge.vars.voice_status == "SPEECH_DETECTED")
    assert(credit_warning_barge.vars.finish_reason == "DTMF")

    local credit_hangup = simulate({"2", "1"}, {"false", "HANGUP"})
    assert(credit_hangup.vars.capture_status == "COMPLETE")
    assert(credit_hangup.vars.voice_status == "SPEECH_DETECTED")
    assert(credit_hangup.vars.finish_reason == "HANGUP")

    local credit_early = simulate({"1", "1"}, {}, credit_audio .. "en/introduction.wav")
    assert(credit_early.vars.submission_type == "CREDIT_REQUEST")
    assert(credit_early.vars.capture_status == "NOT_STARTED")
    assert(credit_early.vars.recording_id == nil and credit_early.beeped == nil)

    local credit_failed = simulate({"2", "1"}, {}, nil, true)
    assert(credit_failed.vars.submission_type == "CREDIT_REQUEST")
    assert(credit_failed.vars.capture_status == "FAILED")
    assert(credit_failed.vars.capture_error == "RECORDING_START_FAILED")
    assert(not io.open(scratch_path(".ready.json"), "rb"))

    local timeout = simulate({"", "", ""})
    assert(#timeout.menus == 3 and #timeout.played == 1)
    assert(timeout.menus[2]:find("language-reminder.wav!", 1, true))
    assert(timeout.played[1]:find("language-goodbye.wav", 1, true))
    assert(timeout.vars.callback_reason == "MENU_TIMEOUT" and timeout.vars.service_id == "")

    local invalid = simulate({"1", "9", "*", "#"})
    assert(#invalid.menus == 4 and invalid.vars.callback_reason == "INVALID_MENU_SELECTION")
    assert(invalid.played[1] == "shared/audio/en/goodbye.wav")
    local early = simulate({"2", "HANGUP"})
    assert(early.vars.callback_reason == "EARLY_HANGUP" and #early.played == 0)

    local warning_barge = simulate({"2", "2"}, {"true", "false", "#"})
    assert(warning_barge.played[1] == "services/access-to-grievance/audio/am/introduction.wav")
    assert(warning_barge.vars.voice_status == "SPEECH_DETECTED")
    assert(warning_barge.vars.finish_reason == "DTMF")
    assert(warning_barge.played_detectors[2]:find("audio/am/no-speech-warning.wav", 1, true))
    assert(warning_barge.vars.capture_status == "COMPLETE")

    local abandoned_recording = simulate({"1", "2"}, {}, "services/access-to-grievance/audio/en/introduction.wav")
    assert(abandoned_recording.vars.submission_type == "RECORDED_GRIEVANCE")
    assert(abandoned_recording.vars.capture_status == "NOT_STARTED")
    assert(abandoned_recording.vars.recording_id == nil and abandoned_recording.beeped == nil)

    local silent = simulate({"1", "2"}, {"true", "PROMPT_DONE", "true"})
    assert(silent.vars.submission_type == "RECORDED_GRIEVANCE")
    assert(silent.vars.voice_status == "NO_SPEECH" and silent.vars.finish_reason == "SILENCE_TIMEOUT")
    assert(silent.played_detectors[1]:match("5000$") and silent.played_detectors[3]:match("5000$"))
    local ready = assert(io.open(scratch_path(".ready.json"), "rb"))
    local payload = ready:read("*a")
    ready:close()
    assert(payload:find('"callerNumber":"+251911111111"', 1, true))
    assert(payload:find('"calledNumber":"+251711111111"', 1, true))

    local spoken = simulate({"1", "2"}, {"false", "false"})
    assert(#spoken.played_detectors == 2)
    assert(spoken.played_detectors[2]:match("249 0$"))
    assert(spoken.vars.voice_status == "SPEECH_DETECTED")
    assert(spoken.vars.finish_reason == "SILENCE_TIMEOUT")

    local partial = simulate({"1", "2"}, {"false", "HANGUP"})
    assert(partial.vars.capture_status == "COMPLETE")
    assert(partial.vars.finish_reason == "HANGUP")

    registry[3] = { digit = "3", id = "example-service", module = "templates.service.module" }
    local extra = simulate({"1", "3"})
    registry[3] = nil
    assert(extra.vars.submission_type == "EXAMPLE_REQUEST")
    assert(extra.menus[2]:find("example-service/audio/en/menu-option.wav", 1, true))
end

local success, error_message = xpcall(test, debug.traceback)
cleanup()
assert(success, error_message)
print("16 Lua call-flow scenarios passed")

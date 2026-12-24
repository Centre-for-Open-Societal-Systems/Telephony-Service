local context = require("shared.context")
local config = require("shared.config")
local prompts = require("shared.prompts")
local recording = require("shared.recording")
local M = {}

function M.run(session, language)
    context.set_service(session, "access-to-credit", "CREDIT_REQUEST")
    local audio = "services/access-to-credit/audio/" .. language:lower() .. "/"
    if config.credit_recording_enabled then
        recording.run(session, audio .. "introduction.wav", audio .. "no-speech-warning.wav")
        return
    end
    prompts.play(session, audio .. "acknowledgement.wav")
    if session:ready() then session:hangup() end
end

return M

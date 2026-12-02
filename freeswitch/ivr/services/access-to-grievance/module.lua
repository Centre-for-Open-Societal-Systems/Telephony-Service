local context = require("shared.context")
local prompts = require("shared.prompts")
local recording = require("shared.recording")
local M = {}

function M.run(session, language)
    context.set_service(session, "access-to-grievance", "RECORDED_GRIEVANCE")
    session:setVariable("voice_status", "NO_SPEECH")
    session:setVariable("capture_status", "NOT_STARTED")
    local audio = "services/access-to-grievance/audio/" .. language:lower() .. "/"
    if not prompts.play(session, audio .. "introduction.wav") then return end
    session:execute("gentones", "%(500,0,1000)")
    if session:ready() then recording.run(session, audio .. "no-speech-warning.wav") end
end

return M

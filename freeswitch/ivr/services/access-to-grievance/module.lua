local context = require("shared.context")
local recording = require("shared.recording")
local M = {}

function M.run(session, language)
    context.set_service(session, "access-to-grievance", "RECORDED_GRIEVANCE")
    local audio = "services/access-to-grievance/audio/" .. language:lower() .. "/"
    recording.run(session, audio .. "introduction.wav", audio .. "no-speech-warning.wav")
end

return M

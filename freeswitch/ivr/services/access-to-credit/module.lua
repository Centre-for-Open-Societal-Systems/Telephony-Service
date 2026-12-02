local context = require("shared.context")
local prompts = require("shared.prompts")
local M = {}

function M.run(session, language)
    context.set_service(session, "access-to-credit", "CREDIT_REQUEST")
    prompts.play(session, "services/access-to-credit/audio/" .. language:lower() .. "/acknowledgement.wav")
    if session:ready() then session:hangup() end
end

return M

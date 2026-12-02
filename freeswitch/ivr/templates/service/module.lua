local context = require("shared.context")
local prompts = require("shared.prompts")
local M = {}

function M.run(session, language)
    local service_id = "example-service"
    context.set_service(session, service_id, "EXAMPLE_REQUEST")
    local path = "services/" .. service_id .. "/audio/" .. language:lower() .. "/acknowledgement.wav"
    if prompts.play(session, path) then session:hangup() end
end

return M

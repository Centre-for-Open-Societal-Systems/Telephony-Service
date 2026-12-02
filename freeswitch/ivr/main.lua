local root = os.getenv("TELEPHONY_IVR_ROOT") or "/opt/telephony/ivr"
package.path = root .. "/?.lua;" .. root .. "/?/init.lua;" .. package.path

local context = require("shared.context")
local menu = require("shared.menu")
local prompts = require("shared.prompts")
local registry = require("registry")

local function end_menu(goodbye)
    if prompts.play(session, goodbye) then session:hangup() end
end

local function run()
    context.initialize(session)
    session:answer()
    session:setVariable("ivr_answer_epoch", tostring(os.time()))
    local language = menu.choose(session, { ["1"] = "EN", ["2"] = "AM" },
        {"shared/audio/language-select.wav"}, "shared/audio/language-reminder.wav")
    if not language then
        end_menu("shared/audio/language-goodbye.wav")
        return
    end
    session:setVariable("ivr_lang", language)
    local choices, options = {}, {}
    for _, service in ipairs(registry) do
        assert(not choices[service.digit], "duplicate menu digit " .. service.digit)
        choices[service.digit] = service
        options[#options + 1] = "services/" .. service.id .. "/audio/" .. language:lower() .. "/menu-option.wav"
    end
    local prefix = "shared/audio/" .. language:lower() .. "/"
    local service = menu.choose(session, choices, options, prefix .. "menu-reminder.wav")
    if not service then
        end_menu(prefix .. "goodbye.wav")
        return
    end
    require(service.module).run(session, language)
end

local ok, err = pcall(run)
if not ok then
    session:setVariable("capture_error", "APPLICATION_ERROR")
    if session:getVariable("capture_status") == "RECORDING" then
        session:setVariable("capture_status", "FAILED")
    end
    freeswitch.consoleLog("ERR", "Telephony IVR failed: " .. tostring(err) .. "\n")
    if session:ready() then session:hangup("NORMAL_TEMPORARY_FAILURE") end
end

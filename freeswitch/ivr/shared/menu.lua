local config = require("shared.config")
local prompts = require("shared.prompts")
local M = {}

-- Accept every physical key here so invalid menu selections consume one attempt.
-- The business choices are validated below rather than hidden by digit-regex retries.
function M.choose(session, options, prompt, reminder)
    local invalid = false
    for attempt = 1, config.menu_attempts do
        if not session:ready() then return nil end
        local files = {}
        if attempt > 1 then files[#files + 1] = reminder end
        for _, path in ipairs(prompt) do files[#files + 1] = path end
        -- One playback and collection operation accepts keypad input during reminders.
        local digit = session:playAndGetDigits(1, 1, 1, config.menu_timeout_ms, "",
            prompts.sequence(files), "", "^[0-9*#A-D]$", "telephony_menu_digit") or ""
        if not session:ready() then return nil end
        if options[digit] then return options[digit] end
        invalid = digit ~= ""
    end
    session:setVariable("callback_reason", invalid and "INVALID_MENU_SELECTION" or "MENU_TIMEOUT")
    return nil
end

return M

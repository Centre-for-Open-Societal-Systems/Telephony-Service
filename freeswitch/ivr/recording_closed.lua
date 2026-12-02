local root = os.getenv("TELEPHONY_IVR_ROOT") or "/opt/telephony/ivr"
package.path = root .. "/?.lua;" .. root .. "/?/init.lua;" .. package.path
session:setAutoHangup(false)
local ok, err = pcall(function() require("shared.recording").closed(session) end)
if not ok then
    session:setVariable("capture_status", "FAILED")
    session:setVariable("capture_error", "RECORDING_FINALIZATION_FAILED")
    freeswitch.consoleLog("ERR", "Recording closed but spool manifest could not be finalized: " .. tostring(err) .. "\n")
end

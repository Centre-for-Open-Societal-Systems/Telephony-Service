local root = os.getenv("TELEPHONY_IVR_ROOT") or "/opt/telephony/ivr"
package.path = root .. "/?.lua;" .. root .. "/?/init.lua;" .. package.path
if session:getVariable("capture_status") ~= "RECORDING" then
    if session:ready() then session:hangup() end
    return
end
local ok, err = pcall(function() require("shared.recording").finish(session, "DTMF") end)
if not ok then
    session:setVariable("capture_status", "FAILED")
    session:setVariable("capture_error", "RECORDING_FINALIZATION_FAILED")
    freeswitch.consoleLog("ERR", "Recording finalization failed: " .. tostring(err) .. "\n")
    if session:ready() then session:hangup("NORMAL_TEMPORARY_FAILURE") end
end

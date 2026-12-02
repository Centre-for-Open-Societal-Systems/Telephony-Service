local json = require("shared.json")
local M = {}

function M.set_service(session, id, submission_type)
    session:setVariable("service_id", id)
    session:setVariable("submission_type", submission_type)
    session:setVariable("callback_reason", "")
    session:setVariable("service_data", "{}")
end

function M.metadata(session)
    local function get(name) return session:getVariable(name) or "" end
    local function nullable(value) return value ~= "" and value or json.null end
    local caller = get("origination_caller_id_number"):match("^%s*(.-)%s*$")
    if caller == "" or caller:lower() == "public" then caller = get("caller_id_number") end
    local start = tonumber(get("call_start_epoch")) or os.time()
    local answered = tonumber(get("ivr_answer_epoch")) or start
    local duration = tonumber(get("billsec")) or math.max(0, os.time() - answered)
    return {
        schemaVersion = 2,
        uniqueId = get("uuid"),
        callerNumber = caller,
        calledNumber = get("lead_did"),
        context = "public",
        timestamp = os.date("!%Y-%m-%dT%H:%M:%SZ", start),
        rawHeaders = { variable_billsec = tostring(duration) },
        serviceId = nullable(get("service_id")),
        submissionType = get("submission_type"),
        ivrLanguage = nullable(get("ivr_lang")),
        recordingId = nullable(get("recording_id")),
        voiceStatus = get("voice_status") ~= "" and get("voice_status") or "NO_SPEECH",
        finishReason = get("finish_reason") ~= "" and get("finish_reason") or "HANGUP",
        callbackReason = nullable(get("callback_reason")),
        captureStatus = get("capture_status") ~= "" and get("capture_status") or "NOT_STARTED",
        captureError = nullable(get("capture_error")),
        serviceData = json.raw(get("service_data") ~= "" and get("service_data") or "{}"),
    }
end

function M.initialize(session)
    session:setVariable("telephony_schema_version", "2")
    session:setVariable("lead_did", session:getVariable("destination_number") or "")
    local start = tonumber(session:getVariable("start_epoch"))
    session:setVariable("call_start_epoch", tostring(start and start > 0 and start or os.time()))
    session:setVariable("submission_type", "CALLBACK_REQUEST")
    session:setVariable("callback_reason", "EARLY_HANGUP")
    session:setVariable("service_id", "")
    session:setVariable("ivr_lang", "")
    session:setVariable("service_data", "{}")
    session:setVariable("voice_status", "NO_SPEECH")
    session:setVariable("finish_reason", "HANGUP")
    session:setVariable("capture_status", "NOT_STARTED")
end

return M

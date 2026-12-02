-- Small JSON writer for spool manifests. No third-party Lua dependency is required.
local M = { null = {} }

function M.raw(value)
    -- Only application-owned service_data is passed here, never a caller's input.
    assert(type(value) == "string" and value:match("^%s*{.*}%s*$"), "service_data must be an encoded JSON object")
    return setmetatable({ value = value }, { __json_raw = true })
end

local function quote(value)
    return '"' .. value:gsub('[%z\1-\31\\"]', function(c)
        local escapes = { ['"'] = '\\"', ['\\'] = '\\\\', ['\n'] = '\\n', ['\r'] = '\\r', ['\t'] = '\\t' }
        return escapes[c] or string.format("\\u%04x", c:byte())
    end) .. '"'
end

function M.encode(value)
    if value == M.null or value == nil then return "null" end
    local kind = type(value)
    if kind == "string" then return quote(value) end
    if kind == "boolean" then return value and "true" or "false" end
    if kind == "number" then
        assert(value == value and value ~= math.huge and value ~= -math.huge, "non-finite JSON number")
        return tostring(value)
    end
    assert(kind == "table", "unsupported JSON value: " .. kind)
    local mt = getmetatable(value)
    if mt and mt.__json_raw then return value.value end
    local count, max, is_array = 0, 0, true
    for k in pairs(value) do
        count = count + 1
        if type(k) ~= "number" or k < 1 or k % 1 ~= 0 then is_array = false else max = math.max(max, k) end
    end
    local parts = {}
    if is_array and count > 0 and max == count then
        for i = 1, count do parts[#parts + 1] = M.encode(value[i]) end
        return "[" .. table.concat(parts, ",") .. "]"
    end
    for k in pairs(value) do assert(type(k) == "string", "JSON object keys must be strings") end
    local keys = {}
    for k in pairs(value) do keys[#keys + 1] = k end
    table.sort(keys)
    for _, k in ipairs(keys) do parts[#parts + 1] = quote(k) .. ":" .. M.encode(value[k]) end
    return "{" .. table.concat(parts, ",") .. "}"
end

return M

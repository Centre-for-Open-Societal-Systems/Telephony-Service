local config = require("shared.config")
local M = {}

function M.play(session, relative)
    if not session:ready() then return false end
    local path = config.path(relative)
    local f = io.open(path, "rb")
    if not f then error("Required approved prompt is missing: " .. relative) end
    f:close()
    session:streamFile(path)
    return session:ready()
end

function M.sequence(paths)
    local absolute = {}
    for _, path in ipairs(paths) do
        absolute[#absolute + 1] = config.path(path)
    end
    return "file_string://" .. table.concat(absolute, "!")
end

return M

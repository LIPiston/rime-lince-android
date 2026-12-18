-- Android reads the existing uvv database only on an explicit settings request.
-- No per-key export, new database, input replay or independently collected data.
local function android_statistics_snapshot(context, env)
    context:set_property("lince_uvv_snapshot", "")
    local ok, result = pcall(function()
        local db = env.store.db
        if not db or (not db:loaded() and not db:open()) then return nil end
        local query = db:query("v1/")
        if not query then return nil end
        local lines, size, count = { "lince-uvv-v1" }, 13, 0
        local today = day_id()
        local cutoff = calendar_day(os.date("*t"), RETENTION_DAYS - 1)
        for key, value in query:iter() do
            if key:sub(1, 3) ~= "v1/" then break end
            local schema, day = key:match("^v1/([%w_%-]+)/(%d%d%d%d%d%d%d%d)$")
            if schema and day >= cutoff and day <= today then
                local data = parse_stats(value)
                if not data then return nil end
                local parts = { schema, day }
                for _, field in ipairs(fields) do
                    parts[#parts + 1] = string.format("%.0f", data[field])
                end
                local line = table.concat(parts, "\t")
                size, count = size + #line + 1, count + 1
                if size > 262144 or count > 2048 then return nil end
                lines[#lines + 1] = line
            end
        end
        return table.concat(lines, "\n")
    end)
    context:set_property("lince_uvv_snapshot", ok and result or "")
end


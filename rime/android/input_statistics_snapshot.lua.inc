-- Android reads the existing uvv database only on an explicit settings request.
-- No per-key export, new database, input replay or independently collected data.
local function android_statistics_snapshot(context, env)
    context:set_property("lince_uvv_snapshot", "")
    local ok, result = pcall(function()
        local db = env.store.db
        if not db or (not db:loaded() and not db:open()) then return nil end
        local query = db:query("v")
        if not query then return nil end
        local origins, totals, scanned = {}, {}, 0
        local legacy_device = db:fetch(DEVICE_KEY) or rime_api.get_user_id()
        local today = day_id()
        local cutoff = calendar_day(os.date("*t"), RETENTION_DAYS - 1)
        for key, value in query:iter() do
            if key:sub(1, 1) ~= "v" then break end
            local device, schema, day = record_key(key, legacy_device)
            if device and schema and schema:match("^[%w_%-]+$") and day >= cutoff and day <= today then
                local data = parse_stats(value)
                if not data then return nil end
                scanned = scanned + 1
                if scanned > 8192 then return nil end
                -- A crash during upstream v1 migration may leave both representations.
                -- Per-device maxima avoid counting the same day's data twice.
                local id = device .. "/" .. schema .. "/" .. day
                local row = origins[id] or { schema = schema, day = day, data = empty_stats() }
                for _, field in ipairs(fields) do
                    row.data[field] = math.max(row.data[field], data[field])
                end
                origins[id] = row
            end
        end
        for _, row in pairs(origins) do
            local id = row.schema .. "\t" .. row.day
            local data = totals[id] or empty_stats()
            for _, field in ipairs(fields) do
                if field == "peak" then data[field] = math.max(data[field], row.data[field])
                else data[field] = data[field] + row.data[field] end
                if data[field] > 9007199254740991 then return nil end
            end
            totals[id] = data
        end
        local keys = {}
        for key in pairs(totals) do keys[#keys + 1] = key end
        table.sort(keys)
        if #keys > 2048 then return nil end
        local lines, size = { "lince-uvv-v1" }, 13
        for _, key in ipairs(keys) do
            local parts = { key }
            for _, field in ipairs(fields) do
                parts[#parts + 1] = string.format("%.0f", totals[key][field])
            end
            local line = table.concat(parts, "\t")
            size = size + #line + 1
            if size > 262144 then return nil end
            lines[#lines + 1] = line
        end
        return table.concat(lines, "\n")
    end)
    context:set_property("lince_uvv_snapshot", ok and result or "")
end


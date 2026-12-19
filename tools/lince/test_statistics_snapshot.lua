-- SPDX-License-Identifier: LGPL-2.1-or-later
local M = dofile(assert(arg[1]))
local properties, writes, queries = {}, 0, 0
local function notifier()
    return { connect = function(self, callback)
        self.fire = callback
        return { disconnect = function() end }
    end }
end
local day = os.date("%Y%m%d")
local old = os.date("%Y%m%d", os.time() - 90 * 86400)
local records = {
    {"v1/lince/" .. day, "12\t3\t10\t20000\t80\t22000"},
    {"v1/double_pinyin/" .. day, "8\t2\t6\t16000\t90"},
    {"v1/lince/" .. old, "1\t1\t0\t0\t0\t0"},
    {"v2/device_a/lince/" .. day, "12\t3\t10\t20000\t80\t22000"},
    {"v2/device_b/lince/" .. day, "4\t1\t2\t10000\t95\t11000"},
}
local context = { input = "nihao", update_notifier = notifier(), commit_notifier = notifier(),
    property_update_notifier = notifier(),
    get_property = function(_, key) return properties[key] or "" end,
    set_property = function(_, key, value) properties[key] = value end,
}
function LevelDb()
    return { loaded = function() return true end, close = function() end,
        query = function()
            queries = queries + 1
            return { iter = function()
                local i = 0
                return function() i = i + 1; if records[i] then return table.unpack(records[i]) end end
            end }
        end,
        update = function() writes = writes + 1; error("snapshot attempted write") end,
        erase = function() writes = writes + 1; error("snapshot attempted prune") end,
        fetch = function() return "device_a" end,
    }
end
rime_api = { get_user_id = function() return "device_a" end }
local env = { engine = { context = context,
    schema = { schema_id = "lince", config = { get_string = function() return nil end } } } }
M.init(env)
assert(queries == 0 and writes == 0, "init performed eager statistics work")
properties.lince_uvv_request = "1"
context.property_update_notifier.fire(context, "lince_uvv_request")
assert(properties.lince_uvv_snapshot:find("lince\t" .. day .. "\t16\t4\t12\t30000\t95\t33000", 1, true))
assert(properties.lince_uvv_snapshot:find("double_pinyin\t" .. day .. "\t8\t2\t6\t16000\t90\t0", 1, true))
assert(not properties.lince_uvv_snapshot:find(old, 1, true))
assert(context.input == "nihao" and writes == 0 and queries == 1)
records[1][2] = "invalid"
context.property_update_notifier.fire(context, "lince_uvv_request")
assert(properties.lince_uvv_snapshot == "", "failed read returned stale statistics")
properties.lince_uvv_request = ""
context.property_update_notifier.fire(context, "lince_uvv_request")
assert(queries == 2, "request cleanup performed another database scan")
-- Snapshot reads never invoke upstream's migration/export lifecycle.
env.store.db = nil
M.fini(env)
print("PASS: read-only v1/v2 multi-device snapshot; migration deduplication; no writes or stale data")

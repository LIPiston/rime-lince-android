-- SPDX-License-Identifier: GPL-3.0-only
-- Exercise the shipped Lua learner using an observable in-memory LevelDb boundary.
local M = dofile(assert(arg[1]))
local now = 1800000000
os.time = function() return now end
local values, calls = {}, {construct = 0, open = 0, read = 0, write = 0, erase = 0}
LevelDb = function(name)
    assert(name == "lince_prediction")
    calls.construct = calls.construct + 1
    local loaded = false
    return {
        loaded = function() return loaded end,
        open = function() calls.open = calls.open + 1; loaded = true; return true end,
        fetch = function(_, key) calls.read = calls.read + 1; return values[key] end,
        update = function(_, key, value)
            assert(key:match("^v1/%d%d%d%d$") and #value <= 1152)
            calls.write = calls.write + 1; values[key] = value; return true
        end,
        erase = function(_, key) calls.erase = calls.erase + 1; values[key] = nil; return true end,
        close = function() loaded = false end,
    }
end
local callbacks = {}
local options, properties = {prediction = true}, {}
local ctx = {
    get_option = function(_, key) return options[key] or false end,
    get_property = function(_, key) return properties[key] or "" end,
    set_property = function(self, key, value)
        properties[key] = value
        for _, callback in ipairs(callbacks) do callback(self, key) end
    end,
    property_update_notifier = {connect = function(_, callback)
        callbacks[#callbacks + 1] = callback
        return {disconnect = function() end}
    end},
}
local state = M.new(ctx)
local function ack(text, selected)
    state:observe(text, selected or false)
    local token = properties.lince_prediction_event
    assert(token and token ~= "")
    ctx:set_property("lince_prediction_ack", token)
end
local function pair(first, second, selected)
    state:reset(); ack(first); ack(second, selected)
end
local function io() return calls.construct + calls.open + calls.read + calls.write + calls.erase end
-- Default off and absent owner session: not even constructing or opening a DB is permitted.
state:observe("你好", false); assert(state:lookup("你好") == "" and io() == 0)
options.prediction_learning = true
state:observe("你好", false); assert(state:lookup("你好") == "" and io() == 0)
ctx:set_property("lince_prediction_session", "editor-a")
for _, name in ipairs({"private_mode", "_no_learning", "ascii_mode"}) do
    options[name] = true
    state:observe("你好", false); assert(state:lookup("你好") == "" and io() == 0)
    options[name] = false
end
-- No acknowledgement means no adjacency or disk write; wrong/replayed/expired tokens cannot learn.
state:observe("你好", false); state:observe("世界", false)
assert(calls.write == 0)
ctx:set_property("lince_prediction_ack", "old-token"); assert(calls.write == 0)
ctx:set_property("lince_prediction_ack", properties.lince_prediction_event)
assert(calls.write == 0)
state:reset(); ack("你好"); state:observe("世界", false)
local expired = properties.lince_prediction_event
now = now + 31
ctx:set_property("lince_prediction_ack", expired); assert(calls.write == 0)
-- A manually typed successor matures only after three observations across two editor sessions.
for index = 1, 3 do
    ctx:set_property("lince_prediction_session", index == 1 and "editor-a" or "editor-b")
    pair("你好", "世界")
end
assert(state:lookup("你好"):find("世界:1", 1, true))
local writes = calls.write
ctx:set_property("lince_prediction_ack", expired); assert(calls.write == writes)
-- Selecting a prediction is acknowledged too, but cannot by itself become strong evidence.
pair("朋友", "再见", true)
assert(state:lookup("朋友") == "再见:0")
-- Switching editors, cursor/reset, failed commit and invalid text all break adjacency.
state:reset(); ack("你好"); ctx:set_property("lince_prediction_session", "editor-c"); ack("朋友")
assert(calls.write == writes + 1)
ctx:set_property("lince_prediction_reset", "1"); ack("世界")
assert(calls.write == writes + 1)
state:observe("ASCII123", false); assert(properties.lince_prediction_event == "")
state:observe(string.rep("汉", 17), false); assert(properties.lince_prediction_event == "")
state:observe("\xff", false); assert(properties.lince_prediction_event == "")
-- Turning learning off must also stop reading already existing history.
options.prediction_learning = false
local before = io(); assert(state:lookup("你好") == "")
state:observe("世界", false); assert(io() == before)
options.prediction_learning = true
for _, name in ipairs({"private_mode", "_no_learning"}) do
    options[name] = true; before = io()
    assert(state:lookup("你好") == ""); state:observe("世界", false)
    ctx:set_property("lince_prediction_clear_confirmed", "editor-c")
    assert(io() == before); options[name] = false
end
-- Fixed slot quota, per-context row cap and wire-size bound hold under more than 2500 contexts.
for index = 1, 10 do pair("容量", utf8.char(0x4e00 + index)) end
for _, value in pairs(values) do
    local rows = 0; for _ in value:gmatch("\n") do rows = rows + 1 end
    assert(rows <= 9 and #value <= 1152)
end
for index = 1, 3000 do pair(utf8.char(0x5000 + index), "测试") end
local slots = 0
for key, value in pairs(values) do
    slots = slots + 1; assert(tonumber(key:sub(4)) < 2500 and #value <= 1152)
end
assert(slots <= 2500)
-- Explicit clear works even when public predictions/ASCII are off, but requires the owner token.
options.prediction = false; options.ascii_mode = true
before = io(); ctx:set_property("lince_prediction_clear_confirmed", "wrong-session"); assert(io() == before)
ctx:set_property("lince_prediction_clear_confirmed", "editor-c")
assert(next(values) == nil and properties.lince_prediction_clear_result == "done" and calls.erase == 2500)
state:close()
print("PASS: prediction learning opt-in, privacy, commit acknowledgement, sessions, quota and confirmed clear")

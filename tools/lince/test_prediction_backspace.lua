-- SPDX-License-Identifier: LGPL-2.1-or-later
-- Exercise the generated processor; the native predictor boundary is simulated.
local M = dofile(assert(arg[1]))
local function key(repr, release)
    return { repr = function() return repr end, release = function() return release or false end }
end
KeyEvent = key

local active, spelling = true, ""
local properties, native_keys = {}, {}
local context = {
    composition = { back = function()
        return active and { has_tag = function(_, tag) return tag == "prediction" end } or nil
    end },
    get_option = function(_, name) return name == "prediction" end,
    set_option = function() error("Dismissing predictions must not change saved options") end,
    set_property = function(_, name, value) properties[name] = value end,
}
local env = { engine = { context = context }, native = { process_key_event = function(_, event)
    local repr = event:repr()
    native_keys[#native_keys + 1] = repr
    if repr == "Escape" then active = false; return 1 end
    if repr == "BackSpace" and spelling ~= "" then
        spelling = spelling:sub(1, -2)
        return 1
    end
    return 2
end } }

local function prediction()
    active = true
    env.pending, env.rounds, env.selection_prefix = { text = "你好" }, 2, true
    properties.lince_prediction_source = "exact"
    properties.lince_prediction_personal = "学习"
end

prediction()
assert(M.func(key("BackSpace", true), env) == 2 and active,
    "A key release must not dismiss predictions")
assert(#native_keys == 0)
assert(M.func(key("BackSpace"), env) == 1, "First BackSpace must be consumed")
assert(not active and #native_keys == 1 and native_keys[1] == "Escape")
assert(env.pending == nil and env.rounds == 0 and not env.selection_prefix)
assert(properties.lince_prediction_source == "none" and properties.lince_prediction_personal == "")
assert(not env.cancel_for_input)
assert(M.func(key("BackSpace"), env) == 2, "Second BackSpace must reach the normal path")
assert(native_keys[2] == "BackSpace")

prediction()
local get_option = context.get_option
context.get_option = function(_, name) return name == "prediction_direct_backspace" or name == "prediction" end
assert(M.func(key("BackSpace"), env) == 0 and not active and env.pending == nil)
context.get_option = get_option
spelling = "ni"
assert(M.func(key("BackSpace"), env) == 1 and spelling == "n")
assert(M.func(key("BackSpace"), env) == 1 and spelling == "")
assert(M.func(key("BackSpace"), env) == 2)
for _, case in ipairs({{"Escape", 1}, {"Delete", 0}, {"space", 2}, {"1", 2}}) do
    prediction()
    -- Plain digits must not select a prediction without the explicit prefix.
    env.selection_prefix = false
    assert(M.func(key(case[1]), env) == case[2], "Changed behavior for " .. case[1])
    assert(not active and env.pending == nil)
end
print("PASS: first BackSpace dismisses predictions; subsequent keys follow the normal path")

-- SPDX-License-Identifier: LGPL-2.1-or-later
-- Runs generated Lua with notifier/DB doubles; no personal profile or real DB is opened.
local M = dofile(assert(arg[1]))
local writes, touches = 0, 0
local function notifier()
    return { connect = function(self, callback)
        self.fire = callback
        return { disconnect = function() end }
    end }
end
local options = {}
local candidate = { type = 'phrase', get_genuine = function(self) return self end }
local context = {
    input = 'nihao', update_notifier = notifier(), commit_notifier = notifier(),
    property_update_notifier = notifier(),
    get_option = function(_, name) return options[name] or false end,
    get_selected_candidate = function() return candidate end,
    get_commit_text = function() return '你好' end,
    get_property = function() return '你' end, set_property = function() end,
}
function LevelDb()
    return { loaded = function() return true end,
        query = function() touches = touches + 1; return { iter = function() return function() return nil end end } end,
        fetch = function() touches = touches + 1; return nil end,
        update = function() writes = writes + 1; return true end,
        close = function() end }
end
rime_api = { get_time_ms = function() return 123456 end }
local env = { engine = { context = context,
    schema = { schema_id = 'lince', config = { get_string = function() return nil end } } } }
M.init(env)
for _, option in ipairs({'_no_learning', 'private_mode'}) do
    options[option] = true
    env.average = { day = 'old', started = 1 }
    context.update_notifier.fire(context)
    context.commit_notifier.fire(context)
    context.property_update_notifier.fire(context, 'lince_stats_commit')
    assert(writes == 0 and touches == 0, 'Sensitive input touched aggregates')
    assert(env.average == nil and env.last_input == '')
    options[option] = false
end
context.update_notifier.fire(context)
context.commit_notifier.fire(context)
assert(writes == 1 and touches > 0, 'Ordinary Chinese input stopped recording')
M.fini(env)
print('PASS: sensitive notifier/direct commits skipped; normal uvv recording retained')

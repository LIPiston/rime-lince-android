-- SPDX-License-Identifier: GPL-3.0-only
local filter = dofile(arg[1])
local segment = {start = 0, _end = 1, has_tag = function(_, tag) return tag == "prediction" end}
local props = {lince_prediction_query = "好", lince_prediction_source = "exact", lince_prediction_personal = ""}
local traditional = false
local ctx = {composition = {back = function() return segment end},
    get_property = function(_, name) return props[name] end,
    get_option = function(_, name) return traditional and name == "traditionalize" end}
function Candidate(kind, start, stop, text, comment)
    assert(start == 0 and stop == 1)
    return {type = kind, text = text, comment = comment, get_genuine = function(self) return self end}
end
local function run(original)
    local output = {}
    function yield(candidate) table.insert(output, candidate.text) end
    filter({iter = function() return coroutine.wrap(function()
        if original then coroutine.yield(Candidate("prediction", 0, 1, original, "")) end
    end) end}, {engine = {context = ctx}})
    return table.concat(output, ",")
end
assert(run() == "")
assert(run("厨师") == "的,呀,啊,吧")
traditional = true
assert(run("廚師") == "廚師")
traditional = false
props.lince_prediction_personal = "朋友"
assert(run("朋友") == "朋友")
props.lince_prediction_personal = ""
props.lince_prediction_source = "suffix"
assert(run("朋友") == "朋友")

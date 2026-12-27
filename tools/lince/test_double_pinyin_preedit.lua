-- SPDX-License-Identifier: GPL-3.0-only
local filter = dofile(arg[1])
local expanded, callback = false, nil
local memory_reads, refreshes, disconnected = 0, 0, 0
local context = {
    get_option = function(_, name) assert(name == "double_pinyin_preedit"); return expanded end,
    option_update_notifier = {connect = function(_, listener)
        callback = listener
        return {disconnect = function() disconnected = disconnected + 1 end}
    end},
    refresh_non_confirmed_composition = function() refreshes = refreshes + 1 end,
}
local env = {engine = {context = context, schema = {config = {
    get_string = function(_, path) assert(path == "translator/dictionary"); return "lince" end,
}}}}
Memory = function(engine, schema, namespace)
    assert(engine == env.engine and schema == engine.schema and namespace == "translator")
    return {
        decode = function(_, code) memory_reads = memory_reads + 1; return code end,
        disconnect = function() disconnected = disconnected + 1 end,
    }
end
local result
yield = function(candidate) assert(result == nil); result = candidate end
filter.init(env)

local checks = 0
local function check(raw, vertices, before, syllables, expected, language)
    context.input, result = raw, nil
    local phrase = {lang_name = language or "lince", code = syllables, preedit = before}
    local candidate = setmetatable({start = vertices[1], _end = vertices[#vertices],
        type = "phrase", text = "原始编码", comment = "kept",
        get_genuine = function() return {to_phrase = function() if language ~= false then return phrase end end} end,
        spans = function() return {vertices = vertices} end,
    }, {
        __index = function(_, key) if key == "preedit" then return phrase.preedit end end,
        -- ShadowCandidate forwards the getter but does not support a preedit setter.
        __newindex = function(_, key) error("unexpected candidate write: " .. key) end,
    })
    filter.func({iter = function()
        local delivered = false
        return function() if not delivered then delivered = true; return candidate end end
    end}, env)
    assert(result.preedit == expected, tostring(result.preedit) .. " ~= " .. expected)
    assert(result == candidate and result.text == "原始编码" and result.comment == "kept")
    checks = checks + 1
end

local pinyin = {"yuan", "shi", "bian", "ma"}
check("yruibmma", {0, 2, 4, 6, 8}, "yuan shi bian ma", pinyin, "yr ui bm ma")
assert(memory_reads == 0) -- Default raw mode does not open a dictionary helper.
check("TQUUBMma", {0, 2, 4, 6, 8}, "TQ UU BM ma", pinyin, "TQ UU BM ma")
check("yr'uibmma", {0, 3, 5, 7, 9}, "yuan shi bian ma", pinyin, "yr'ui bm ma")
check("yr'uibmma", {0, 2, 5, 7, 9}, "yuan shi bian ma", pinyin, "yr'ui bm ma")
check("yr uibmma", {0, 3, 5, 7, 9}, "yuan shi bian ma", pinyin, "yr ui bm ma")
check("yruibmma", {4, 6, 8}, "bian ma", {"bian", "ma"}, "bm ma")
check("u", {0, 1}, "sh", {"shi"}, "u")
check("yruibmm", {0, 2, 4, 6, 7}, "yuan shi bian m", pinyin, "yr ui bm m")
check("hello", {0, 5}, "hello", {"hello"}, "hello", "melt_eng")
check("hello", {0, 5}, "hello", {}, "hello", false) -- Non-Phrase English candidates.
check("/fh", {0, 3}, "/fh", {}, "/fh", false) -- Symbol translator candidates.
check("V(2-1)", {0, 6}, "V(2-1)", {}, "V(2-1)")
check("yr", {0, 3}, "yuan", {"yuan"}, "yuan") -- Invalid spans never guess offsets.

expanded = true
callback(context, "double_pinyin_preedit")
callback(context, "emoji")
assert(refreshes == 1)
check("yruibmma", {0, 2, 4, 6, 8}, "yuan shi bian ma", pinyin, "yuan shi bian ma")
check("TQUUBMma", {0, 2, 4, 6, 8}, "TQ UU BM ma", pinyin, "yuan shi bian ma")
check("u", {0, 1}, "u", {"shi"}, "shi")
check("yruibmma", {4, 6, 8}, "bm ma", {"bian", "ma"}, "bian ma")
check("yr", {0, 2}, "yr", pinyin, "yr") -- Word completion must not invent typed syllables.
check("hello", {0, 5}, "hello", {"hello"}, "hello", "melt_eng")
check("hello", {0, 5}, "hello", {}, "hello", false)
check("/fh", {0, 3}, "/fh", {}, "/fh", false)
expanded = false
check("yruibmma", {0, 2, 4, 6, 8}, "yuan shi bian ma", pinyin, "yr ui bm ma")
filter.fini(env)
assert(disconnected == 2)
print("double-pinyin preedit: " .. checks .. " cases passed")

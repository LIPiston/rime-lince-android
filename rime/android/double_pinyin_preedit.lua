-- SPDX-License-Identifier: GPL-3.0-only
-- Android presentation only: retain genuine candidates, order and learning targets.
local M = {}
local option = "double_pinyin_preedit"

local function raw_preedit(candidate, input, vertices)
    if #vertices < 2 or vertices[1] ~= candidate.start or vertices[#vertices] ~= candidate._end then return end
    local parts = {}
    local previous = ""
    for i = 2, #vertices do
        local first, last = vertices[i - 1], vertices[i]
        if first < 0 or last <= first or last > #input then return end
        local part = input:sub(first + 1, last)
        if not part:match("^[a-zA-Z ';]+$") then return end
        if i > 2 and not previous:match("[ ']$") and not part:match("^[ ']") then
            parts[#parts + 1] = " "
        end
        parts[#parts + 1] = part
        previous = part
    end
    return table.concat(parts)
end

function M.init(env)
    local config = env.engine.schema.config
    env.dictionary = config:get_string("translator/dictionary")
    env.connection = env.engine.context.option_update_notifier:connect(function(context, name)
        if name == option then context:refresh_non_confirmed_composition() end
    end)
end

function M.func(translation, env)
    local context = env.engine.context
    local expanded = context:get_option(option)
    for candidate in translation:iter() do
        local phrase = candidate:get_genuine():to_phrase()
        if phrase and phrase.lang_name == env.dictionary then
            local vertices = candidate:spans().vertices
            local text
            if expanded then
                -- Decode the actual candidate, including ambiguous merged 14-key input.
                -- No learning callback is installed on this read-only dictionary helper.
                env.memory = env.memory or Memory(env.engine, env.engine.schema, "translator")
                local syllables = env.memory:decode(phrase.code)
                -- Do not display untyped word-completion syllables as pressed input.
                if #syllables > 0 and #syllables == #vertices - 1 then text = table.concat(syllables, " ") end
            else
                text = raw_preedit(candidate, context.input, vertices)
            end
            if text and text ~= candidate.preedit then
                phrase.preedit = text
            end
        end
        yield(candidate)
    end
end

function M.fini(env)
    if env.connection then env.connection:disconnect() end
    if env.memory then env.memory:disconnect() end
end

return M

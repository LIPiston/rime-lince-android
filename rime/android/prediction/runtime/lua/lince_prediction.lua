-- SPDX-License-Identifier: GPL-3.0-only
-- 历史查询适配参考并改写自 LufsX 及贡献者的 lua/predict_history.lua：
-- https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/lua/predict_history.lua
-- 上游许可：https://github.com/LufsX/rime/blob/01f2125a13f0d8feb22c2582d2e2582c133ba320/LICENSE
-- 完整许可与归属：others/docs/licenses/LufsX-rime-{GPL-3.0,NOTICE}.txt。
-- 2026-12-19 LIPiston 改写：固定原生查询回调顺序、仅查本次提交、
-- 增加四次上限、隐私／重置处理、取消按键和反引号再按 1..4 选词。
-- 数据仍由原生插件查询；这里只保留当前提交和轮数，不展开预测库。
local M = {}
local word_types = {phrase = true, sentence = true, user_phrase = true,
    table = true, user_table = true, completion = true, prediction = true}

local function han(text)
    if not text or text == "" then return false end
    for _, cp in utf8.codes(text) do
        if not ((cp >= 0x3400 and cp <= 0x4dbf) or
            (cp >= 0x4e00 and cp <= 0x9fff) or
            (cp >= 0x20000 and cp <= 0x323af)) then return false end
    end
    return true
end

local function predicting(ctx)
    local seg = ctx.composition:back()
    return seg and seg:has_tag("prediction")
end

local function allowed(ctx)
    return ctx:get_option("prediction") and not ctx:get_option("ascii_mode")
        and not ctx:get_option("private_mode") and not ctx:get_option("_no_learning")
end

local function query_key(text, ctx, env, personal, allow_generic)
    if not env.keys then
        env.keys = ReverseDb("lince-prediction-resources/keys.bin")
    end
    -- Last contiguous Chinese run only: never concatenate across Latin/digits.
    local run, any_han = "", false
    for _, cp in utf8.codes(text) do
        local char = utf8.char(cp)
        if han(char) then run, any_han = run .. char, true else run = "" end
    end
    local chars = {}
    for _, cp in utf8.codes(run) do chars[#chars + 1] = utf8.char(cp) end
    if #chars > 16 then
        run = table.concat(chars, "", #chars - 15)
        chars = {}
        for _, cp in utf8.codes(run) do chars[#chars + 1] = utf8.char(cp) end
    end
    if run ~= "" then
        local result = env.keys:lookup(run)
        if result ~= "" then return run, "exact" end
    end
    -- At most three extra mmap lookups, only explicitly reviewed 2..4-char keys.
    for size = 4, 2, -1 do
        if #chars > size then
            local suffix = table.concat(chars, "", #chars - size + 1)
            local result = env.keys:lookup(suffix)
            if result == "s" then return suffix, "suffix" end
        end
    end
    if allow_generic and any_han
        and env.keys:lookup("$") ~= "" then return "$", "generic" end
end

function M.init(env)
    local ctx = env.engine.context
    env.rounds = 0
    env.limit = env.engine.schema.config:get_int("lince_prediction/max_selections") or 4
    if env.engine.schema.config:get_bool("lince_prediction/experimental_learning") then
        env.learner = require("lince_prediction_learning").new(ctx)
    end
    env.commit = ctx.commit_notifier:connect(function(c)
        env.selection_prefix = false
        env.fresh_commit = true
        local candidate = c:get_selected_candidate()
        local record = c.commit_history:back()
        env.pending = nil
        if not allowed(c) or not record or not candidate then
            env.rounds = 0
            c:set_property("lince_prediction_source", "none")
            c:set_property("lince_prediction_personal", "")
            env.generic_pending, env.personal_pending = false, false
            if env.learner then env.learner:reset() end
            return
        end
        local is_prediction = predicting(c)
        env.rounds = is_prediction and (env.rounds + 1) or 0
        -- 仅恢复本次 commit 尾部同类型候选的原文；不累积先前的 commit。
        -- 与 Rime CommitHistory 的相邻同类型合并及 confirmed 分段保持一致。
        local comp = c.composition:toSegmentation()
        local original = candidate:get_genuine()
        if not word_types[original.type] then
            c:set_property("lince_prediction_source", "none")
            env.generic_pending, env.personal_pending = false, false
            if env.learner then env.learner:reset() end
            return
        end
        local query = original.text
        for i = comp.size - 2, 0, -1 do
            local segment = comp:get_at(i)
            if segment.status == "kConfirmed" then break end
            local previous = segment:get_selected_candidate()
            if not previous or previous.type ~= candidate.type then break end
            query = previous:get_genuine().text .. query
        end
        if env.learner then env.learner:observe(query, is_prediction) end
        if (not is_prediction or env.rounds < env.limit) then
            env.pending = {text = query, type = is_prediction and "prediction" or "phrase"}
        end
    end)
    -- 临时替换只包围原生 update 查询，结束后恢复显示历史。
    -- 未发生新 commit 的 clear/refresh 不得重新查询陈旧历史或起始项 $。
    env.before = ctx.update_notifier:connect(function(c)
        if env.building or env.swapped or c:is_composing() then return end
        env.selection_prefix = false
        local inserted = false
        if c.commit_history:empty() then
            c.commit_history:push("", "raw")
            inserted = true
        end
        local record = c.commit_history:back()
        if not record then return end
        env.swapped = {record = record, text = record.text, type = record.type, inserted = inserted}
        local pending = env.pending
        env.pending = nil
        if env.learner and not pending and not env.fresh_commit and not env.cancel_for_input then
            env.learner:reset()
        end
        env.fresh_commit = false
        c:set_property("lince_prediction_personal", "")
        if pending and allowed(c) then
            local personal = env.learner and env.learner:lookup(pending.text) or ""
            c:set_property("lince_prediction_personal", personal)
            env.personal_pending = personal ~= ""
            local query, mode = query_key(pending.text, c, env, env.personal_pending,
                pending.type ~= "prediction")
            c:set_property("lince_prediction_query", query or "")
            env.generic_pending = not env.personal_pending and not query
                and pending.type ~= "prediction"
                and han(pending.text)
            local personal_only = env.personal_pending and not query
            record.text = query or (personal_only and "$" or "")
            record.type = query and pending.type or (personal_only and "prediction" or "raw")
            c:set_property("lince_prediction_source", personal_only and "personal"
                or env.generic_pending and "generic" or mode or "none")
        else
            record.text, record.type = "", "raw"
            env.generic_pending = false
        end
    end, -1)
    -- 在前后回调之间创建原生 processor，固定 notifier 的调用顺序。
    env.native = assert(Component.Processor(env.engine, "", "predictor"),
        "lince prediction requires librime-predict")
    env.after = ctx.update_notifier:connect(function(c)
        if env.swapped then
            local s = env.swapped
            s.record.text, s.record.type = s.text, s.type
            if s.inserted then c.commit_history:pop_back() end
            env.swapped = nil
        end
        if env.personal_pending and not env.building then
            env.personal_pending = false
            if not c:is_composing() then
                env.building = true
                local seg = Segment(0, 0)
                seg.tags = Set{"prediction", "placeholder"}
                c.composition:push_back(seg)
                c:refresh_non_confirmed_composition()
                env.building = false
            end
        end
    end)
    env.option = ctx.option_update_notifier:connect(function(c, name)
        if name == "prediction" or name == "prediction_learning"
            or name == "private_mode" or name == "_no_learning"
            or name == "ascii_mode" or name == "traditionalization" or name == "emoji" then
            env.pending, env.rounds = nil, 0
            env.selection_prefix = false
            c:set_property("lince_prediction_source", "none")
            if env.learner then env.learner:reset() end
            if predicting(c) then
                env.native:process_key_event(KeyEvent("Escape"))
            end
        end
    end)
    -- Explicit producer contract, separate from statistics (which consumes its
    -- property). Only select_character emits this; raw/pasted text is excluded.
    env.direct = ctx.property_update_notifier:connect(function(c, name)
        if name == "lince_prediction_session" or name == "lince_prediction_reset" then
            env.pending, env.rounds = nil, 0
            env.generic_pending, env.personal_pending, env.selection_prefix = false, false, false
            c:set_property("lince_prediction_source", "none")
            c:set_property("lince_prediction_personal", "")
            if predicting(c) then env.native:process_key_event(KeyEvent("Escape")) end
            return
        end
        if name ~= "lince_prediction_direct" then return end
        local text = c:get_property(name)
        if text == "" then return end
        c:set_property(name, "")
        env.selection_prefix = false
        env.pending, env.rounds = nil, 0
        env.fresh_commit = true
        if env.learner then env.learner:observe(text, false) end
        if allowed(c) and han(text) then env.pending = {text = text, type = "phrase"} end
    end)
end

function M.func(key, env)
    local ctx = env.engine.context
    if key:release() then return 2 end
    local repr = key:repr()
    if env.learner and (repr == "BackSpace" or repr == "Delete" or repr == "Escape"
        or repr == "Return" or repr == "Left" or repr == "Right" or repr == "Home" or repr == "End") then
        env.learner:reset()
    end
    if predicting(ctx) then
        -- 只在联想菜单中，先按反引号再按数字选词；无需修饰键。
        if allowed(ctx) and (repr == "grave" or repr == "`") then
            env.selection_prefix = true
            return 1
        end
        local index = env.selection_prefix and repr:match("^([1-4])$")
        env.selection_prefix = false
        if index and allowed(ctx) then
            ctx:select(tonumber(index) - 1)
            return 1
        end
        env.pending, env.rounds = nil, 0
        ctx:set_property("lince_prediction_source", "none")
        ctx:set_property("lince_prediction_personal", "")
        env.cancel_for_input = true
        env.native:process_key_event(KeyEvent("Escape"))
        env.cancel_for_input = false
        -- Android：联想时退格收起当前联想，并交由编辑器直接删字。
        if repr == "Escape" then return 1 end
        if repr == "BackSpace" then return 0 end
        -- Delete 仍交还宿主，保留删除编辑器内容的既有行为。
        if repr == "Delete" then return 0 end
    else
        env.selection_prefix = false
    end
    return env.native:process_key_event(key)
end

function M.fini(env)
    if env.learner then env.learner:close() end
    env.direct:disconnect()
    env.option:disconnect()
    env.after:disconnect()
    env.before:disconnect()
    env.commit:disconnect()
    env.native = nil
end

return M

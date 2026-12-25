-- SPDX-License-Identifier: GPL-3.0-only
-- Android: curated exact replies, compiled once with the prediction filter.
local replies = {
    ["好"] = {"的", "呀", "啊", "吧"},
    ["收到"] = {"了", "谢谢", "好的", "你的"},
    ["可以"] = {"吗", "的", "啊", "帮我"},
    ["等我"] = {"一下", "一会儿", "回来"},
    ["一起"] = {"去", "吃饭", "看看", "玩"},
}
local function chat_replies(ctx, segment, items)
    if ctx:get_property("lince_prediction_source") ~= "exact" or
        ctx:get_property("lince_prediction_personal") ~= "" or
        ctx:get_option("traditionalization") or ctx:get_option("traditionalize") then return items end
    local words = replies[ctx:get_property("lince_prediction_query")]
    if not words or #items == 0 then return items end
    local result = {}
    for i, text in ipairs(words) do
        result[i] = Candidate("prediction", segment.start, segment._end, text, "")
    end
    return result
end
-- 2026-12-19 LIPiston，GPL-3.0-only。补齐两种 predictor 的静态候选数限制。
return function(input, env)
    local segment = env.engine.context.composition:back()
    local prediction = segment and segment:has_tag("prediction")
    local items, weak, seen = {}, nil, {}
    for candidate in input:iter() do
        if not prediction then
            yield(candidate)
        elseif candidate:get_genuine().type == "prediction" then
            -- Emoji 滤镜可能扩增候选；只保留中文接续，最终菜单再裁剪。
            local text_only = true
            for _, cp in utf8.codes(candidate.text) do
                if not ((cp >= 0x3400 and cp <= 0x4dbf) or
                    (cp >= 0x4e00 and cp <= 0x9fff) or
                    (cp >= 0x20000 and cp <= 0x323af)) then text_only = false; break end
            end
            if text_only then
                local source = env.engine.context:get_property("lince_prediction_source")
                if source == "personal" and candidate.comment ~= "个人" then
                    goto continue
                end
                if candidate.comment == "个人" and candidate.quality < 0 then
                    weak = weak or candidate
                elseif not seen[candidate.text] then
                    items[#items + 1] = candidate
                    seen[candidate.text] = true
                end
                if candidate.comment ~= "个人" then
                    if source == "generic" then candidate.comment = "通用"
                    elseif source == "suffix" then candidate.comment = "词尾" end
                end
            end
            ::continue::
        end
    end
    if prediction then
        if weak and not seen[weak.text] then items[math.min(#items + 1, 4)] = weak end
        items = chat_replies(env.engine.context, segment, items)
        for index = 1, math.min(#items, 4) do yield(items[index]) end
    end
end

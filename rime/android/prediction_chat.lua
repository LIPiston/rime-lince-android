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

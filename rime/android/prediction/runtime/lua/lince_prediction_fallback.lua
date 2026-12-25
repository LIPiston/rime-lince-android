-- SPDX-License-Identifier: GPL-3.0-only
-- Explicit low-relatedness fallback. It is created only after a legal Han
-- commit by lince_prediction.lua; an empty Rime context never invokes it.
return function(input, seg, env)
    if not seg:has_tag("prediction") or env.engine.context:get_property("lince_prediction_source") ~= "generic" then
        return
    end
    local last = env.engine.context.commit_history:back()
    if not last or last.type == "punct" or last.type == "raw" or last.type == "thru"
        or last.type == "prediction" then return end
    for index, word in ipairs({"的", "了", "呢", "吗"}) do
        local candidate = Candidate("prediction", seg.start, seg._end, word, "通用")
        candidate.quality = 4 - index
        yield(candidate)
    end
end

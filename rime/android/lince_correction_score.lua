-- SPDX-License-Identifier: GPL-3.0-only
-- Android probe metadata. Ordinary menus and learning are unchanged.
return function(input, env)
  local context = env.engine.context
  local probe = context:get_option("_lince_correction_probe")
    and context:get_option("private_mode") and context:get_option("_no_learning")
  for cand in input:iter() do
    if probe then
      local phrase = cand:get_genuine():to_phrase()
      local weight = phrase and phrase.weight
      if weight and weight == weight and weight <= 0 and weight > -10000 then
        -- quality is often zero for composed sentences. Phrase.weight also
        -- exposes Sentence's accumulated dictionary/grammar log weight.
        local metadata = string.format("LC1:%d:%d:%.12g", cand.start, cand._end, weight)
        yield(ShadowCandidate(cand, cand.type, cand.text, metadata, false))
      else
        yield(cand)
      end
    else
      yield(cand)
    end
  end
end
